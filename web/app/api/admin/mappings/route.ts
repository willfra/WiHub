import zlib from "zlib";
import { NextResponse } from "next/server";
import { recordAdminAuditLog, requireAdminUser } from "@/lib/adminAuth";
import { ensureAuditAndTelemetrySchema, getSql } from "@/lib/db";
import { clampInt, clampText, filterR8MappingText, retraceStacktrace } from "@/lib/telemetrySanitizer";

const MAX_COMPRESSED_BYTES = 3_800_000; // Safe margin below Vercel 4.5 MB serverless limit
const MAX_STORED_MAPPING_BYTES = 3_500_000;

export async function GET() {
  try {
    const auth = await requireAdminUser();
    if (!auth.ok) return auth.response;

    const sql = getSql();
    await ensureAuditAndTelemetrySchema(sql);

    const rows = await sql`
      SELECT version_code, app_version, filtered, LENGTH(mapping_text)::int AS size_bytes, uploaded_at
      FROM r8_proguard_mappings
      ORDER BY version_code DESC
      LIMIT 30
    `;

    return NextResponse.json({
      mappings: rows.map((r) => ({
        versionCode: Number(r.version_code),
        appVersion: String(r.app_version || ""),
        filtered: Boolean(r.filtered),
        sizeBytes: Number(r.size_bytes ?? 0),
        uploadedAt: r.uploaded_at ? new Date(r.uploaded_at as string).toISOString() : null,
      })),
    });
  } catch (err) {
    console.error("[admin/mappings GET]", err);
    return NextResponse.json({ error: "Erro ao listar mappings R8." }, { status: 500 });
  }
}

/**
 * Uploads an R8 mapping.txt for a given versionCode.
 * Supports:
 * 1) Raw gzipped request body (`Content-Encoding: gzip` with query `?versionCode=33&appVersion=1.19.0&filterCritical=true`), OR
 * 2) JSON body with `{ versionCode, appVersion, mappingGzipBase64, filterCritical }` or `{ versionCode, appVersion, mappingText, filterCritical }`.
 */
export async function POST(req: Request) {
  try {
    const auth = await requireAdminUser();
    if (!auth.ok) return auth.response;

    const contentEncoding = (req.headers.get("content-encoding") ?? "").toLowerCase();
    const contentType = (req.headers.get("content-type") ?? "").toLowerCase();
    const url = new URL(req.url);

    let versionCode: number | null = null;
    let appVersion = "";
    let filterCritical = true;
    let rawMapping = "";

    if (contentEncoding.includes("gzip") && !contentType.includes("application/json")) {
      versionCode = clampInt(url.searchParams.get("versionCode"), 1, 10_000_000);
      appVersion = clampText(url.searchParams.get("appVersion"), 24);
      filterCritical = url.searchParams.get("filterCritical") !== "false";

      const compressed = Buffer.from(await req.arrayBuffer());
      if (compressed.byteLength === 0 || compressed.byteLength > MAX_COMPRESSED_BYTES) {
        return NextResponse.json({ error: "Arquivo gzip vazio ou acima do limite (3,8 MB)." }, { status: 413 });
      }
      rawMapping = zlib.gunzipSync(compressed).toString("utf8");
    } else {
      const body = (await req.json()) as {
        versionCode?: number;
        appVersion?: string;
        mappingText?: string;
        mappingGzipBase64?: string;
        filterCritical?: boolean;
      };
      versionCode = clampInt(body.versionCode, 1, 10_000_000);
      appVersion = clampText(body.appVersion, 24);
      filterCritical = body.filterCritical !== false;

      if (typeof body.mappingGzipBase64 === "string" && body.mappingGzipBase64.trim()) {
        const compressed = Buffer.from(body.mappingGzipBase64.trim(), "base64");
        if (compressed.byteLength > MAX_COMPRESSED_BYTES) {
          return NextResponse.json({ error: "Payload gzip excede o limite permitido." }, { status: 413 });
        }
        rawMapping = zlib.gunzipSync(compressed).toString("utf8");
      } else if (typeof body.mappingText === "string") {
        rawMapping = body.mappingText;
      }
    }

    if (!versionCode) {
      return NextResponse.json({ error: "Informe um versionCode válido (ex.: 33)." }, { status: 400 });
    }
    if (!rawMapping.trim()) {
      return NextResponse.json({ error: "Conteúdo de mapping.txt vazio." }, { status: 400 });
    }

    let textToStore = rawMapping;
    let keptClasses = 0;
    let totalClasses = 0;

    if (filterCritical || Buffer.byteLength(rawMapping, "utf8") > MAX_STORED_MAPPING_BYTES) {
      const filtered = filterR8MappingText(rawMapping);
      textToStore = filtered.filteredText;
      keptClasses = filtered.keptClasses;
      totalClasses = filtered.totalClasses;
      filterCritical = true;
    }

    if (!textToStore.trim()) {
      return NextResponse.json(
        { error: "Nenhuma classe relevante (com.wihub.* / Media3 / OkHttp / Coil) encontrada no mapping.txt." },
        { status: 400 }
      );
    }
    if (Buffer.byteLength(textToStore, "utf8") > MAX_STORED_MAPPING_BYTES) {
      return NextResponse.json(
        { error: "Mapping ainda excede 3,5 MB após filtragem." },
        { status: 413 }
      );
    }

    const sql = getSql();
    await ensureAuditAndTelemetrySchema(sql);

    await sql`
      INSERT INTO r8_proguard_mappings (version_code, app_version, mapping_text, filtered, uploaded_by, uploaded_at)
      VALUES (${versionCode}, ${appVersion}, ${textToStore}, ${filterCritical}, ${auth.admin.id}, NOW())
      ON CONFLICT (version_code) DO UPDATE
      SET app_version = CASE WHEN EXCLUDED.app_version <> '' THEN EXCLUDED.app_version ELSE r8_proguard_mappings.app_version END,
          mapping_text = EXCLUDED.mapping_text,
          filtered = EXCLUDED.filtered,
          uploaded_by = EXCLUDED.uploaded_by,
          uploaded_at = NOW()
    `;

    await recordAdminAuditLog({
      adminUserId: auth.admin.id,
      action: "r8_mapping_uploaded",
      targetType: "r8_proguard_mappings",
      targetId: String(versionCode),
      details: {
        appVersion,
        filtered: filterCritical,
        keptClasses,
        totalClasses,
        sizeBytes: Buffer.byteLength(textToStore, "utf8"),
      },
    });

    return NextResponse.json({
      ok: true,
      versionCode,
      appVersion,
      filtered: filterCritical,
      keptClasses,
      totalClasses,
      sizeBytes: Buffer.byteLength(textToStore, "utf8"),
    });
  } catch (err) {
    console.error("[admin/mappings POST]", err);
    return NextResponse.json({ error: "Erro ao salvar mapping R8." }, { status: 500 });
  }
}

/**
 * Retraces an obfuscated stacktrace on demand using the stored mapping for versionCode.
 */
export async function PUT(req: Request) {
  try {
    const auth = await requireAdminUser();
    if (!auth.ok) return auth.response;

    const body = (await req.json()) as {
      versionCode?: number;
      stacktrace?: string;
    };
    const versionCode = clampInt(body.versionCode, 1, 10_000_000);
    const stacktrace = typeof body.stacktrace === "string" ? body.stacktrace : "";
    if (!versionCode || !stacktrace.trim()) {
      return NextResponse.json({ error: "Informe versionCode e stacktrace." }, { status: 400 });
    }

    const sql = getSql();
    await ensureAuditAndTelemetrySchema(sql);

    const rows = await sql`
      SELECT mapping_text FROM r8_proguard_mappings WHERE version_code = ${versionCode} LIMIT 1
    `;
    if (rows.length === 0) {
      return NextResponse.json(
        { error: `Nenhum mapping.txt cadastrado para versionCode ${versionCode}.` },
        { status: 404 }
      );
    }

    const retraced = retraceStacktrace(stacktrace, String(rows[0].mapping_text));
    return NextResponse.json({ ok: true, versionCode, retraced });
  } catch (err) {
    console.error("[admin/mappings PUT]", err);
    return NextResponse.json({ error: "Erro ao desofuscar stacktrace." }, { status: 500 });
  }
}
