import { ensureCloudSyncSchema, getSql } from "./db";

export const MAX_SYNC_BATCH_SIZE = 500;

export interface SyncWatchProgressPayload {
  contentId: string;
  mediaType: "movie" | "series";
  title: string;
  subtitle: string;
  backdropUrl: string;
  streamUrl: string;
  positionMs: number;
  durationMs: number;
  logoUrl: string;
  streamLabel: string;
  completed: boolean;
  hiddenFromContinue: boolean;
  sourceManifestUrl: string;
  updatedAtMs: number;
  deletedAtMs: number;
}

export interface SyncLibraryItemPayload {
  listType: "favorite" | "watch_later";
  contentId: string;
  mediaType: "movie" | "series";
  name: string;
  posterUrl: string;
  backgroundUrl: string;
  releaseInfo: string;
  imdbRating: string;
  description: string;
  logoUrl: string;
  sourceManifestUrl: string;
  releasedAt: string;
  savedAsUpcoming: boolean;
  addedAtMs: number;
  updatedAtMs: number;
  deletedAtMs: number;
}

function cleanStr(raw: unknown, maxLen: number): string {
  if (typeof raw !== "string") return "";
  return raw.trim().slice(0, maxLen);
}

function cleanNonNegInt(raw: unknown, fallback = 0): number {
  const num =
    typeof raw === "number"
      ? raw
      : typeof raw === "string" && raw.trim() !== ""
      ? Number(raw.trim())
      : NaN;
  if (!Number.isFinite(num) || num < 0) return fallback;
  return Math.floor(num);
}

function cleanMediaType(raw: unknown): "movie" | "series" {
  return String(raw ?? "").trim().toLowerCase() === "series" ? "series" : "movie";
}

export function sanitizeWatchProgressBatch(raw: unknown): SyncWatchProgressPayload[] {
  if (!Array.isArray(raw)) return [];
  const byId = new Map<string, SyncWatchProgressPayload>();
  for (const entry of raw.slice(0, MAX_SYNC_BATCH_SIZE)) {
    if (!entry || typeof entry !== "object") continue;
    const obj = entry as Record<string, unknown>;
    const contentId = cleanStr(obj.contentId, 160);
    if (!contentId) continue;
    const updatedAtMs = cleanNonNegInt(obj.updatedAtMs, Date.now());
    const existing = byId.get(contentId);
    if (existing && existing.updatedAtMs > updatedAtMs) continue;

    byId.set(contentId, {
      contentId,
      mediaType: cleanMediaType(obj.mediaType),
      title: cleanStr(obj.title, 220),
      subtitle: cleanStr(obj.subtitle, 220),
      backdropUrl: cleanStr(obj.backdropUrl, 600),
      streamUrl: cleanStr(obj.streamUrl, 1200),
      positionMs: cleanNonNegInt(obj.positionMs, 0),
      durationMs: cleanNonNegInt(obj.durationMs, 0),
      logoUrl: cleanStr(obj.logoUrl, 600),
      streamLabel: cleanStr(obj.streamLabel, 180),
      completed: Boolean(obj.completed),
      hiddenFromContinue: Boolean(obj.hiddenFromContinue),
      sourceManifestUrl: cleanStr(obj.sourceManifestUrl, 600),
      updatedAtMs,
      deletedAtMs: cleanNonNegInt(obj.deletedAtMs, 0),
    });
  }
  return Array.from(byId.values());
}

export function sanitizeLibraryBatch(raw: unknown): SyncLibraryItemPayload[] {
  if (!Array.isArray(raw)) return [];
  const byKey = new Map<string, SyncLibraryItemPayload>();
  for (const entry of raw.slice(0, MAX_SYNC_BATCH_SIZE)) {
    if (!entry || typeof entry !== "object") continue;
    const obj = entry as Record<string, unknown>;
    const listTypeRaw = cleanStr(obj.listType, 32).toLowerCase();
    if (listTypeRaw !== "favorite" && listTypeRaw !== "watch_later") continue;
    const contentId = cleanStr(obj.contentId, 160);
    if (!contentId) continue;

    const updatedAtMs = cleanNonNegInt(obj.updatedAtMs, cleanNonNegInt(obj.addedAtMs, Date.now()));
    const key = `${listTypeRaw}::${contentId}`;
    const existing = byKey.get(key);
    if (existing && existing.updatedAtMs > updatedAtMs) continue;

    byKey.set(key, {
      listType: listTypeRaw,
      contentId,
      mediaType: cleanMediaType(obj.mediaType),
      name: cleanStr(obj.name, 220),
      posterUrl: cleanStr(obj.posterUrl, 600),
      backgroundUrl: cleanStr(obj.backgroundUrl, 600),
      releaseInfo: cleanStr(obj.releaseInfo, 80),
      imdbRating: cleanStr(obj.imdbRating, 24),
      description: cleanStr(obj.description, 1500),
      logoUrl: cleanStr(obj.logoUrl, 600),
      sourceManifestUrl: cleanStr(obj.sourceManifestUrl, 600),
      releasedAt: cleanStr(obj.releasedAt, 64),
      savedAsUpcoming: Boolean(obj.savedAsUpcoming),
      addedAtMs: cleanNonNegInt(obj.addedAtMs, updatedAtMs),
      updatedAtMs,
      deletedAtMs: cleanNonNegInt(obj.deletedAtMs, 0),
    });
  }
  return Array.from(byKey.values());
}

/**
 * Pure Last-Write-Wins helper (unit-testable without database).
 */
export function resolveLwwRecord<T extends { updatedAtMs: number }>(
  existing: T | null,
  incoming: T
): T {
  if (!existing) return incoming;
  return incoming.updatedAtMs >= existing.updatedAtMs ? incoming : existing;
}

export async function syncUserMediaDelta(params: {
  userId: string;
  sinceMs: number;
  watchProgress: SyncWatchProgressPayload[];
  libraryItems: SyncLibraryItemPayload[];
}): Promise<{
  serverTimeMs: number;
  watchProgress: SyncWatchProgressPayload[];
  libraryItems: SyncLibraryItemPayload[];
}> {
  const sql = getSql();
  await ensureCloudSyncSchema(sql);

  const { userId, watchProgress, libraryItems } = params;
  const sinceMs = cleanNonNegInt(params.sinceMs, 0);

  for (const w of watchProgress) {
    await sql`
      INSERT INTO user_watch_progress (
        user_id, content_id, media_type, title, subtitle, backdrop_url, stream_url,
        position_ms, duration_ms, logo_url, stream_label, completed,
        hidden_from_continue, source_manifest_url, updated_at_ms, deleted_at_ms
      )
      VALUES (
        ${userId}, ${w.contentId}, ${w.mediaType}, ${w.title}, ${w.subtitle}, ${w.backdropUrl},
        ${w.streamUrl}, ${w.positionMs}, ${w.durationMs}, ${w.logoUrl}, ${w.streamLabel},
        ${w.completed}, ${w.hiddenFromContinue}, ${w.sourceManifestUrl},
        ${w.updatedAtMs}, ${w.deletedAtMs}
      )
      ON CONFLICT (user_id, content_id) DO UPDATE
      SET media_type = EXCLUDED.media_type,
          title = CASE WHEN EXCLUDED.title <> '' THEN EXCLUDED.title ELSE user_watch_progress.title END,
          subtitle = CASE WHEN EXCLUDED.subtitle <> '' THEN EXCLUDED.subtitle ELSE user_watch_progress.subtitle END,
          backdrop_url = CASE WHEN EXCLUDED.backdrop_url <> '' THEN EXCLUDED.backdrop_url ELSE user_watch_progress.backdrop_url END,
          stream_url = CASE WHEN EXCLUDED.stream_url <> '' THEN EXCLUDED.stream_url ELSE user_watch_progress.stream_url END,
          position_ms = EXCLUDED.position_ms,
          duration_ms = GREATEST(EXCLUDED.duration_ms, CASE WHEN EXCLUDED.completed THEN user_watch_progress.duration_ms ELSE 0 END),
          logo_url = CASE WHEN EXCLUDED.logo_url <> '' THEN EXCLUDED.logo_url ELSE user_watch_progress.logo_url END,
          stream_label = CASE WHEN EXCLUDED.stream_label <> '' THEN EXCLUDED.stream_label ELSE user_watch_progress.stream_label END,
          completed = EXCLUDED.completed,
          hidden_from_continue = EXCLUDED.hidden_from_continue,
          source_manifest_url = CASE WHEN EXCLUDED.source_manifest_url <> '' THEN EXCLUDED.source_manifest_url ELSE user_watch_progress.source_manifest_url END,
          updated_at_ms = EXCLUDED.updated_at_ms,
          deleted_at_ms = EXCLUDED.deleted_at_ms
      WHERE EXCLUDED.updated_at_ms >= user_watch_progress.updated_at_ms
    `;
  }

  for (const l of libraryItems) {
    await sql`
      INSERT INTO user_library_items (
        user_id, list_type, content_id, media_type, name, poster_url, background_url,
        release_info, imdb_rating, description, logo_url, source_manifest_url,
        released_at, saved_as_upcoming, added_at_ms, updated_at_ms, deleted_at_ms
      )
      VALUES (
        ${userId}, ${l.listType}, ${l.contentId}, ${l.mediaType}, ${l.name}, ${l.posterUrl},
        ${l.backgroundUrl}, ${l.releaseInfo}, ${l.imdbRating}, ${l.description}, ${l.logoUrl},
        ${l.sourceManifestUrl}, ${l.releasedAt}, ${l.savedAsUpcoming},
        ${l.addedAtMs}, ${l.updatedAtMs}, ${l.deletedAtMs}
      )
      ON CONFLICT (user_id, list_type, content_id) DO UPDATE
      SET media_type = EXCLUDED.media_type,
          name = CASE WHEN EXCLUDED.name <> '' THEN EXCLUDED.name ELSE user_library_items.name END,
          poster_url = CASE WHEN EXCLUDED.poster_url <> '' THEN EXCLUDED.poster_url ELSE user_library_items.poster_url END,
          background_url = CASE WHEN EXCLUDED.background_url <> '' THEN EXCLUDED.background_url ELSE user_library_items.background_url END,
          release_info = CASE WHEN EXCLUDED.release_info <> '' THEN EXCLUDED.release_info ELSE user_library_items.release_info END,
          imdb_rating = CASE WHEN EXCLUDED.imdb_rating <> '' THEN EXCLUDED.imdb_rating ELSE user_library_items.imdb_rating END,
          description = CASE WHEN EXCLUDED.description <> '' THEN EXCLUDED.description ELSE user_library_items.description END,
          logo_url = CASE WHEN EXCLUDED.logo_url <> '' THEN EXCLUDED.logo_url ELSE user_library_items.logo_url END,
          source_manifest_url = CASE WHEN EXCLUDED.source_manifest_url <> '' THEN EXCLUDED.source_manifest_url ELSE user_library_items.source_manifest_url END,
          released_at = CASE WHEN EXCLUDED.released_at <> '' THEN EXCLUDED.released_at ELSE user_library_items.released_at END,
          saved_as_upcoming = EXCLUDED.saved_as_upcoming,
          added_at_ms = CASE WHEN EXCLUDED.added_at_ms > 0 THEN EXCLUDED.added_at_ms ELSE user_library_items.added_at_ms END,
          updated_at_ms = EXCLUDED.updated_at_ms,
          deleted_at_ms = EXCLUDED.deleted_at_ms
      WHERE EXCLUDED.updated_at_ms >= user_library_items.updated_at_ms
    `;
  }

  const serverTimeMs = Date.now();
  const [remoteWatchRows, remoteLibRows] = await Promise.all([
    sql`
      SELECT content_id, media_type, title, subtitle, backdrop_url, stream_url,
             position_ms, duration_ms, logo_url, stream_label, completed,
             hidden_from_continue, source_manifest_url, updated_at_ms, deleted_at_ms
      FROM user_watch_progress
      WHERE user_id = ${userId} AND updated_at_ms > ${sinceMs}
      ORDER BY updated_at_ms ASC
      LIMIT 1000
    `,
    sql`
      SELECT list_type, content_id, media_type, name, poster_url, background_url,
             release_info, imdb_rating, description, logo_url, source_manifest_url,
             released_at, saved_as_upcoming, added_at_ms, updated_at_ms, deleted_at_ms
      FROM user_library_items
      WHERE user_id = ${userId} AND updated_at_ms > ${sinceMs}
      ORDER BY updated_at_ms ASC
      LIMIT 1000
    `,
  ]);

  return {
    serverTimeMs,
    watchProgress: remoteWatchRows.map((r) => ({
      contentId: String(r.content_id),
      mediaType: cleanMediaType(r.media_type),
      title: String(r.title ?? ""),
      subtitle: String(r.subtitle ?? ""),
      backdropUrl: String(r.backdrop_url ?? ""),
      streamUrl: String(r.stream_url ?? ""),
      positionMs: Number(r.position_ms ?? 0),
      durationMs: Number(r.duration_ms ?? 0),
      logoUrl: String(r.logo_url ?? ""),
      streamLabel: String(r.stream_label ?? ""),
      completed: Boolean(r.completed),
      hiddenFromContinue: Boolean(r.hidden_from_continue),
      sourceManifestUrl: String(r.source_manifest_url ?? ""),
      updatedAtMs: Number(r.updated_at_ms ?? 0),
      deletedAtMs: Number(r.deleted_at_ms ?? 0),
    })),
    libraryItems: remoteLibRows.map((r) => ({
      listType: String(r.list_type) === "watch_later" ? "watch_later" : "favorite",
      contentId: String(r.content_id),
      mediaType: cleanMediaType(r.media_type),
      name: String(r.name ?? ""),
      posterUrl: String(r.poster_url ?? ""),
      backgroundUrl: String(r.background_url ?? ""),
      releaseInfo: String(r.release_info ?? ""),
      imdbRating: String(r.imdb_rating ?? ""),
      description: String(r.description ?? ""),
      logoUrl: String(r.logo_url ?? ""),
      sourceManifestUrl: String(r.source_manifest_url ?? ""),
      releasedAt: String(r.released_at ?? ""),
      savedAsUpcoming: Boolean(r.saved_as_upcoming),
      addedAtMs: Number(r.added_at_ms ?? 0),
      updatedAtMs: Number(r.updated_at_ms ?? 0),
      deletedAtMs: Number(r.deleted_at_ms ?? 0),
    })),
  };
}
