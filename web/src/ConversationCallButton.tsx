import { Phone } from "lucide-react";
import { useLocation, useNavigate } from "react-router";
import { Button, VStack } from "./ui";
import { useEffect, useState } from "react";
import { desktopRewindBusy } from "./DesktopRewind";
import { stopReading } from "./read-aloud";
import { conversationCallTarget } from "./conversation-call";

export function ConversationCallButton({
  target,
}: {
  target: ReturnType<typeof conversationCallTarget>;
}) {
  const navigate = useNavigate();
  const location = useLocation();
  const [notice, setNotice] = useState("");
  useEffect(() => {
    if (!notice) return;
    const timer = setTimeout(() => setNotice(""), 3000);
    return () => clearTimeout(timer);
  }, [notice]);
  if (!target) return null;
  return (
    <VStack className="auto-read" gap={0}>
      <Button
        label={`Call ${target.name}`}
        icon={<Phone />}
        isIconOnly
        variant="ghost"
        onClick={async () => {
          if (await desktopRewindBusy()) {
            setNotice(
              `Rewind is using the microphone. Stop Rewind to call ${target.name}.`,
            );
            return;
          }
          stopReading();
          navigate(target.path, { state: location.state });
        }}
      />
      {notice && (
        <small className="auto-read-notice" role="status">
          {notice}
        </small>
      )}
    </VStack>
  );
}
