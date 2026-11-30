import { Button, HStack } from "./ui";
import { avatars, avatarURL } from "./personal-agent";
export function AvatarChoice({
  value,
  onChange,
  isDisabled = false,
}: {
  value?: number;
  onChange: (value: number) => void;
  isDisabled?: boolean;
}) {
  return (
    <HStack
      className="avatar-options"
      gap={2}
      wrap="wrap"
      role="group"
      aria-label="Choose your agent avatar"
    >
      {/* Impo's default look comes first; each look keeps its stored index. */}
      {avatars
        .map((a, i) => [a, i] as const)
        .sort(([a], [b]) => Number(b === "impo") - Number(a === "impo"))
        .map(([a, i]) => (
          <Button
            className={`avatar-choice ${i === value ? "selected" : ""}`}
            key={a}
            label={a === "impo" ? "Impo" : a[0].toUpperCase() + a.slice(1)}
            variant="agent-look"
            aria-pressed={i === value}
            isDisabled={isDisabled}
            onClick={() => onChange(i)}
          >
            <img src={avatarURL(i)} alt="" />
          </Button>
        ))}
    </HStack>
  );
}
