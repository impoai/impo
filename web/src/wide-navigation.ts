import type { DrawnLook } from "./spaces";

export const groupTabs = (inFamily: boolean) =>
  inFamily ? ["/members", "/location", "/tasks", "/files", "/gadgets", "/agent", "/toymix"] as const
    : ["/tasks", "/files", "/rewind", "/gadgets", "/agent"] as const;

export type CircleTab = ReturnType<typeof groupTabs>[number];

export function circleDestination(tab: CircleTab) {
  if (tab === "/members") return spaceSettingsRoute("family");
  if (tab === "/agent") return spaceSettingsRoute("agent");
  return tab;
}

export function circleTab(pathname: string, search: string, hash: string, inFamily: boolean) {
  const params = new URLSearchParams(search);
  if ((pathname === "/rewind" && params.has("note")) || (pathname === "/tasks" && params.has("edit"))) return;
  if (pathname === "/settings" && (!inSpaceSettings(search) || params.has("received") || params.has("create") || params.has("invites"))) return;
  const path = pathname === "/settings" ? hash === "#family" ? "/members" : hash === "#agent" ? "/agent" : undefined
    : pathname === "/members" || pathname === "/agent" ? undefined : pathname;
  return groupTabs(inFamily).find((tab) => tab === path);
}

export function spaceSettingsRoute(panel: string, params?: Record<string, string>) {
  const search = new URLSearchParams({ ...params, space: "1" });
  return `/settings?${search}#${panel}`;
}

export const inSpaceSettings = (search: string) => new URLSearchParams(search).get("space") === "1";

const groupSearchKey = (name: string) => name.normalize("NFC").toUpperCase().normalize("NFC");

export function matchesGroup(query: string, name: string, look: DrawnLook) {
  const words = groupSearchKey(query.replace(/^\p{White_Space}+|\p{White_Space}+$/gu, ""));
  return !words || groupSearchKey(name).includes(words) ||
    (look.kind === "family" && look.people.some((person) => groupSearchKey(person.name).includes(words)));
}
