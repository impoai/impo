import { useInfiniteQuery, useQuery, useQueryClient, type InfiniteData } from "@tanstack/react-query";
import {
  driveItemKey, driveItemsKey, driveKey, driveSkillsKey, getDriveItem, getDriveItems, getDriveSkills,
  type DriveDetail, type DriveFilter, type DriveListing, type DriveSkills,
} from "./api/drive";
import { ApiError } from "./api/client";
import { forgetKeptDriveSkills, keepDrive, keptDrive, keptDriveListItem, keptSkillsKey, removeKeptDriveItem } from "./drive-kept";
import { useSession } from "./session";

export function driveReadDenied(error: unknown) {
  return error instanceof ApiError && [401, 403, 404].includes(error.status);
}

export function useDriveItems(parentId: string | null, filter: DriveFilter, enabled = true) {
  const { api } = useSession();
  const queryKey = driveItemsKey(parentId, filter);
  const key = JSON.stringify(queryKey);
  return useInfiniteQuery({
    queryKey,
    enabled,
    initialPageParam: null as string | null,
    getNextPageParam: (lastPage) => lastPage.nextCursor || undefined,
    initialData: () => {
      const page = keptDrive<DriveListing>(api.scope, key);
      return page && { pages: [page], pageParams: [null] };
    },
    staleTime: 0,
    retry: false,
    queryFn: async ({ pageParam, signal }) => {
      const listing = await getDriveItems(api, parentId, filter, pageParam, signal);
      signal.throwIfAborted();
      api.controller.signal.throwIfAborted();
      if (!pageParam && !filter.fileId) keepDrive(api.scope, key, listing);
      return listing;
    },
  });
}

export function useDriveItem(id: string | undefined) {
  const { api } = useSession();
  const queryKey = driveItemKey(id ?? "");
  const key = JSON.stringify(queryKey);
  return useQuery({
    queryKey,
    enabled: !!id,
    initialData: () => id ? keptDrive<DriveDetail>(api.scope, key) : undefined,
    staleTime: 0,
    retry: false,
    queryFn: async ({ signal }) => {
      try {
        const detail = await getDriveItem(api, id!, signal);
        signal.throwIfAborted();
        api.controller.signal.throwIfAborted();
        keepDrive(api.scope, key, detail);
        return detail;
      } catch (error) {
        if (id && driveReadDenied(error) && !signal.aborted && !api.controller.signal.aborted)
          removeKeptDriveItem(api.scope, id);
        throw error;
      }
    },
  });
}

export function useDriveSkills(enabled = true) {
  const { api } = useSession();
  const query = useQuery({
    queryKey: driveSkillsKey(api.scope),
    enabled,
    initialData: () => keptDrive<DriveSkills>(api.scope, keptSkillsKey),
    staleTime: 0,
    retry: false,
    queryFn: async ({ signal }) => {
      try {
        const skills = await getDriveSkills(api, signal);
        signal.throwIfAborted();
        api.controller.signal.throwIfAborted();
        keepDrive(api.scope, keptSkillsKey, skills);
        return skills;
      } catch (error) {
        if (driveReadDenied(error) && !signal.aborted && !api.controller.signal.aborted) forgetKeptDriveSkills(api.scope);
        throw error;
      }
    },
  });
  return {
    data: driveReadDenied(query.error) ? undefined : query.data,
    error: query.error,
    isPaused: query.isPaused,
    isFetching: query.isFetching,
    refetch: query.refetch,
  };
}

export function useKeptDriveListItem(id: string) {
  const { api } = useSession();
  const cache = useQueryClient();
  const lists = cache.getQueriesData<InfiniteData<DriveListing>>({ queryKey: [...driveKey, "list"] });
  for (const [key, list] of lists.sort(([a], [b]) => (cache.getQueryState(b)?.dataUpdatedAt ?? 0) - (cache.getQueryState(a)?.dataUpdatedAt ?? 0))) {
    if (driveReadDenied(cache.getQueryState(key)?.error)) continue;
    const item = list?.pages.flatMap(({ items }) => items).find((item) => item.id === id);
    if (item) return item;
  }
  return keptDriveListItem(api.scope, id);
}
