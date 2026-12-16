export interface ResizedImageResult {
  blob: Blob;
  mime: string;
  previewUrl: string;
  width: number;
  height: number;
}

const MAX_TARGET_WIDTH = 1920;
const MAX_TARGET_HEIGHT = 1080;
const MAX_TARGET_BYTES = 500 * 1024; // 500 KB client target

function loadImageElement(file: File): Promise<HTMLImageElement> {
  return new Promise((resolve, reject) => {
    const objectUrl = URL.createObjectURL(file);
    const img = new Image();
    img.onload = () => {
      URL.revokeObjectURL(objectUrl);
      resolve(img);
    };
    img.onerror = () => {
      URL.revokeObjectURL(objectUrl);
      reject(new Error("Não foi possível ler a imagem selecionada."));
    };
    img.src = objectUrl;
  });
}

function canvasToBlob(canvas: HTMLCanvasElement, mime: string, quality: number): Promise<Blob | null> {
  return new Promise((resolve) => {
    canvas.toBlob((blob) => resolve(blob), mime, quality);
  });
}

/**
 * Resizes and compresses a user-selected image on the browser to at most 1920x1080
 * and <= 500 KB (WebP with JPEG fallback) before uploading to the ephemeral relay queue.
 */
export async function compressWallpaperForTv(file: File): Promise<ResizedImageResult> {
  const img = await loadImageElement(file);
  const srcW = img.naturalWidth || img.width;
  const srcH = img.naturalHeight || img.height;
  if (srcW < 64 || srcH < 64) {
    throw new Error("A imagem é muito pequena. Escolha uma foto com resolução maior.");
  }

  let scale = Math.min(1, MAX_TARGET_WIDTH / srcW, MAX_TARGET_HEIGHT / srcH);
  let width = Math.max(1, Math.round(srcW * scale));
  let height = Math.max(1, Math.round(srcH * scale));

  const canvas = document.createElement("canvas");
  const ctx = canvas.getContext("2d");
  if (!ctx) {
    throw new Error("Seu navegador não suporta processamento de imagem.");
  }

  const renderAt = (w: number, h: number) => {
    canvas.width = w;
    canvas.height = h;
    ctx.imageSmoothingEnabled = true;
    ctx.imageSmoothingQuality = "high";
    ctx.drawImage(img, 0, 0, w, h);
  };

  renderAt(width, height);

  // Detect WebP encoding support cleanly
  const probe = await canvasToBlob(canvas, "image/webp", 0.85);
  const preferredMime = probe && probe.type === "image/webp" ? "image/webp" : "image/jpeg";

  const qualities = [0.86, 0.78, 0.7, 0.62, 0.52];
  let bestBlob: Blob | null = null;

  for (const q of qualities) {
    const candidate = await canvasToBlob(canvas, preferredMime, q);
    if (!candidate) continue;
    bestBlob = candidate;
    if (candidate.size <= MAX_TARGET_BYTES) {
      break;
    }
  }

  // If still above 500 KB (very noisy photo), step down resolution to 1280x720
  if (bestBlob && bestBlob.size > MAX_TARGET_BYTES && (width > 1280 || height > 720)) {
    scale = Math.min(1, 1280 / srcW, 720 / srcH);
    width = Math.max(1, Math.round(srcW * scale));
    height = Math.max(1, Math.round(srcH * scale));
    renderAt(width, height);
    for (const q of [0.8, 0.68, 0.56]) {
      const candidate = await canvasToBlob(canvas, preferredMime, q);
      if (!candidate) continue;
      bestBlob = candidate;
      if (candidate.size <= MAX_TARGET_BYTES) break;
    }
  }

  if (!bestBlob) {
    throw new Error("Não foi possível otimizar a imagem.");
  }

  return {
    blob: bestBlob,
    mime: bestBlob.type || preferredMime,
    previewUrl: URL.createObjectURL(bestBlob),
    width,
    height,
  };
}
