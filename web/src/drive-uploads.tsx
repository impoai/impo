import { createContext, useContext, useEffect, useRef, useState, type ReactNode } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { createDriveItem, driveKey } from "./api/drive";
import { uploadAttachment, type Attachment } from "./attachments";
import type { DriveUploadKind } from "./DriveDialogs";
import { driveTitle } from "./drive-text";
import { useActiveOwner } from "./FamilyContext";
import { t } from "./i18n/runtime";
import { maxFileBytes } from "./video-rules";
import { useSession } from "./session";

export type UploadJob = { itemId: string; parentId: string | null; attachment: Attachment; completed: boolean };

interface DriveUploads {
  count: number;
  failed: readonly UploadJob[];
  upload: (files: File[], parentId: string | null, fileKind: DriveUploadKind) => boolean;
  retry: (job: UploadJob) => void;
  dismiss: (job: UploadJob) => void;
  watch: () => () => void;
}

const Uploads = createContext<DriveUploads | undefined>(undefined);

export function DriveUploadsProvider({ children }: { children: ReactNode }) {
  const { api, account } = useSession();
  const cache = useQueryClient();
  const { notice, showNotice, dismissNotice } = useActiveOwner();
  const [count, setCount] = useState(0);
  const [failed, setFailed] = useState<readonly UploadJob[]>([]);
  const failures = useRef<readonly UploadJob[]>([]);
  const queue = useRef<UploadJob[]>([]);
  const running = useRef(false);
  const mounted = useRef(false);
  const watchers = useRef(0);
  const shown = useRef<string>(undefined);
  const current = useRef({ notice, dismissNotice });
  current.current = { notice, dismissNotice };
  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; };
  }, []);
  function setFailures(next: readonly UploadJob[]) {
    failures.current = next;
    setFailed(next);
  }
  async function add(jobs: UploadJob[]) {
    queue.current.push(...jobs);
    setCount((value) => value + jobs.length);
    if (running.current) return;
    running.current = true;
    try {
      while (queue.current.length) {
        const job = queue.current.shift()!;
        try {
          if (!job.completed) {
            await uploadAttachment(api, job.attachment, account, "drive");
            job.completed = true;
          }
          await createDriveItem(api, { id: job.itemId, kind: "file", attachmentId: job.attachment.id, parentId: job.parentId });
          if (!api.controller.signal.aborted) void cache.invalidateQueries({ queryKey: driveKey });
        } catch {
          if (api.controller.signal.aborted) return;
          setFailures([...failures.current, job]);
          if (mounted.current && !watchers.current) {
            shown.current = t("drive.uploadsFailedAway", { count: failures.current.length, place: driveTitle(!!api.owner) });
            showNotice(shown.current);
          }
        } finally {
          if (!api.controller.signal.aborted) setCount((value) => value - 1);
        }
      }
    } finally {
      running.current = false;
      queue.current = [];
    }
  }
  const uploads: DriveUploads = {
    count, failed,
    upload(files, parentId, fileKind) {
      const valid = files.filter((file) => file.size > 0 && file.size <= maxFileBytes &&
        (fileKind !== "markdown" || /\.md$/i.test(file.name)));
      if (valid.length) void add(valid.map((file) => ({
        itemId: crypto.randomUUID(), parentId, completed: false,
        attachment: { id: crypto.randomUUID(), previewId: crypto.randomUUID(), file, status: "uploading" },
      })));
      return valid.length === files.length;
    },
    retry(job) {
      setFailures(failures.current.filter((item) => item !== job));
      void add([job]);
    },
    dismiss(job) {
      setFailures(failures.current.filter((item) => item !== job));
    },
    watch() {
      watchers.current++;
      if (shown.current && current.current.notice === shown.current) current.current.dismissNotice();
      shown.current = undefined;
      return () => { watchers.current--; };
    },
  };
  return <Uploads.Provider value={uploads}>{children}</Uploads.Provider>;
}

export function useDriveUploads() {
  const uploads = useContext(Uploads)!;
  const watch = useRef(uploads.watch);
  watch.current = uploads.watch;
  useEffect(() => watch.current(), []);
  return uploads;
}
