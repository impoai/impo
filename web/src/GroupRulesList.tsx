import { t } from "./i18n/runtime";

const rules = {
  join: ["groupRules.sharedChat", "groupRules.privateJoin", "groupRules.locationPrivate", "groupRules.ownUsage"],
  ask: ["groupRules.askLogo", "groupRules.askVisible", "groupRules.askReturn"],
  move: ["groupRules.moveUse", "groupRules.moveShares", "groupRules.moveBack"],
  photo: ["groupRules.photosVisible", "groupRules.photosAsk", "groupRules.photosOriginals"],
} as const;

export function GroupRulesList({ kind, testId }: { kind: keyof typeof rules; testId?: string }) {
  return (
    <ul className="muted settings-help" role="list" style={{ listStyle: "disc", margin: 0, paddingInlineStart: "var(--spacing-5)" }} data-testid={testId}>
      {rules[kind].map((key) => <li key={key}>{t(key)}</li>)}
    </ul>
  );
}
