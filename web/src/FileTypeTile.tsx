import { VStack } from "@astryxdesign/core/Layout";
import { File, FileArchive, FileCode, FileHeadphone, FileImage, FilePlay, FileSpreadsheet, FileText, Presentation } from "lucide-react";
import { fileType } from "./file-types";

const icons = {
  file: File,
  "file-archive": FileArchive,
  "file-audio": FileHeadphone,
  "file-code": FileCode,
  "file-image": FileImage,
  "file-spreadsheet": FileSpreadsheet,
  "file-text": FileText,
  "file-video": FilePlay,
  presentation: Presentation,
};

export function FileTypeTile({ name, mediaType }: { name: string; mediaType?: string }) {
  const { color, icon } = fileType(name, mediaType);
  const Icon = icons[icon];
  return <VStack as="span" className="file-type-tile" style={{ backgroundColor: color }}
    hAlign="center" vAlign="center" aria-hidden="true">
    <Icon size={21} />
  </VStack>;
}
