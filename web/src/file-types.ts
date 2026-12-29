export const fileTypes = {
  types: [
    { id: "pdf", color: "#D93025", icon: "file-text",
      extensions: ["pdf"], mediaTypes: ["application/pdf"] },
    { id: "document", color: "#1A73E8", icon: "file-text",
      extensions: ["doc", "docx", "docm", "dot", "dotx", "odt", "rtf", "pages", "wpd"],
      mediaTypes: ["application/msword", "application/vnd.openxmlformats-officedocument.wordprocessingml.*",
        "application/vnd.ms-word.*", "application/vnd.oasis.opendocument.text", "application/rtf", "text/rtf",
        "application/vnd.apple.pages"] },
    { id: "spreadsheet", color: "#188038", icon: "file-spreadsheet",
      extensions: ["xls", "xlsx", "xlsm", "xlsb", "csv", "tsv", "ods", "numbers"],
      mediaTypes: ["application/vnd.ms-excel", "application/vnd.ms-excel.*",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.*",
        "application/vnd.oasis.opendocument.spreadsheet", "text/csv", "text/tab-separated-values",
        "application/vnd.apple.numbers"] },
    { id: "presentation", color: "#E37400", icon: "presentation",
      extensions: ["ppt", "pptx", "pptm", "pps", "ppsx", "odp", "key"],
      mediaTypes: ["application/vnd.ms-powerpoint", "application/vnd.ms-powerpoint.*",
        "application/vnd.openxmlformats-officedocument.presentationml.*",
        "application/vnd.oasis.opendocument.presentation", "application/vnd.apple.keynote"] },
    { id: "image", color: "#8E24AA", icon: "file-image",
      extensions: ["png", "jpg", "jpeg", "gif", "webp", "heic", "heif", "avif", "bmp", "tif", "tiff", "svg", "ico", "dng", "psd"],
      mediaTypes: ["image/*"] },
    { id: "video", color: "#D81B60", icon: "file-video",
      extensions: ["mp4", "m4v", "mov", "webm", "mkv", "avi", "wmv", "flv", "3gp", "mpeg", "mpg"],
      mediaTypes: ["video/*"] },
    { id: "audio", color: "#00897B", icon: "file-audio",
      extensions: ["mp3", "m4a", "aac", "wav", "flac", "ogg", "oga", "opus", "aiff", "aif", "amr", "wma", "caf"],
      mediaTypes: ["audio/*"] },
    { id: "archive", color: "#795548", icon: "file-archive",
      extensions: ["zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "zst", "iso", "dmg"],
      mediaTypes: ["application/zip", "application/x-zip-compressed", "application/vnd.rar", "application/x-rar-compressed",
        "application/x-7z-compressed", "application/x-tar", "application/gzip", "application/x-gzip",
        "application/x-bzip2", "application/x-xz", "application/zstd"] },
    { id: "code", color: "#3F51B5", icon: "file-code",
      extensions: ["js", "mjs", "cjs", "jsx", "ts", "tsx", "py", "swift", "kt", "kts", "java", "c", "h", "cc", "cpp", "hpp",
        "m", "mm", "cs", "go", "rs", "rb", "php", "sh", "zsh", "bash", "html", "htm", "css", "scss", "json",
        "yaml", "yml", "toml", "xml", "sql", "ipynb", "lua", "dart", "r", "scala", "vue", "svelte"],
      mediaTypes: ["application/json", "application/javascript", "text/javascript", "application/xml", "text/xml",
        "text/html", "text/css", "application/x-sh", "application/sql", "application/yaml",
        "application/x-yaml", "application/x-python", "text/x-*"] },
    { id: "text", color: "#5F6368", icon: "file-text",
      extensions: ["txt", "md", "markdown", "log", "rst", "tex", "srt", "vtt"], mediaTypes: ["text/*"] },
  ],
  fallback: { id: "other", color: "#80868B", icon: "file" },
} as const;

export function fileExtension(name: string) {
  const basename = name.slice(Math.max(name.lastIndexOf("/"), name.lastIndexOf("\\")) + 1);
  const dot = basename.lastIndexOf(".");
  return dot > 0 ? basename.slice(dot + 1).toLowerCase() : "";
}

export function fileMediaType(mediaType: string) {
  return mediaType.split(";", 1)[0].trim().toLowerCase();
}

export function fileType(name: string, mediaType = "") {
  const extension = fileExtension(name);
  const mime = fileMediaType(mediaType);
  return fileTypes.types.find(({ extensions }) => extensions.some((value) => value === extension)) ??
    fileTypes.types.find(({ mediaTypes }) => mediaTypes.some((pattern) =>
      pattern.endsWith("*") ? mime.startsWith(pattern.slice(0, -1)) : mime === pattern)) ??
    fileTypes.fallback;
}

const sizeUnits = ["kilobyte", "megabyte", "gigabyte", "terabyte", "petabyte"] as const;

export function formatChatFileSize(bytes: number, locale: string): string {
  if (bytes < 1000)
    return new Intl.NumberFormat(locale, { maximumFractionDigits: 0 }).format(bytes) + " B";
  let size = bytes / 1000;
  let index = 0;
  while (size >= 1000 && index < sizeUnits.length - 1) {
    size /= 1000;
    index++;
  }
  const fractionDigits = size < 10 ? 1 : 0;
  return new Intl.NumberFormat(locale, {
    style: "unit", unit: sizeUnits[index], unitDisplay: "short",
    minimumFractionDigits: fractionDigits, maximumFractionDigits: fractionDigits,
  }).format(size);
}
