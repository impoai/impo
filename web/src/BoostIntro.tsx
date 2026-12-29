import { t } from "./i18n/runtime";
import { useEffect, useState } from "react";
import { useNavigate } from "react-router";
import { Button, Dialog, DialogBody, DialogHeader, HStack, VStack } from "./ui";
import { useActiveOwner, useSpaceLook } from "./FamilyContext";
import { useSession } from "./session";
import { SpaceRowPicture } from "./SpacesPage";
import { BoostLines } from "./Boost";
import { spaceSettingsRoute } from "./wide-navigation";
import { boostIntroKey, showsBoostIntro } from "./boosts";

const seenOnDevice = new Set<string>();

function seenHere(key: string) {
  try {
    return seenOnDevice.has(key) || localStorage.getItem(key) === "1";
  } catch {
    return seenOnDevice.has(key);
  }
}

function keepSeen(key: string) {
  seenOnDevice.add(key);
  try { localStorage.setItem(key, "1"); } catch {}
}

export function BoostIntro() {
  const { api, account } = useSession();
  const { newCircle } = useActiveOwner();
  const look = useSpaceLook();
  const navigate = useNavigate();
  const [open, setOpen] = useState(false);
  const key = boostIntroKey(account);
  const due = look.kind === "family" && showsBoostIntro(api.owner, account, seenHere(key), !!newCircle);
  useEffect(() => {
    if (!due || seenHere(key)) return;
    keepSeen(key);
    setOpen(true);
  }, [due, key]);
  if (!open || look.kind !== "family") return null;
  const close = () => setOpen(false);
  return (
    <Dialog isOpen width={420} onOpenChange={(next) => { if (!next) close(); }} data-testid="boost.intro">
      <DialogHeader title={t("boost.benefitTitle")} onOpenChange={(next) => { if (!next) close(); }} />
      <DialogBody>
        <VStack gap={4}>
          <HStack hAlign="center"><SpaceRowPicture choice={{ look, boosted: true }} /></HStack>
          <BoostLines />
          <HStack hAlign="end" gap={2}>
            <Button label={t("boost.openBoost")} variant="secondary" data-testid="boost.intro.open" onClick={() => {
              close();
              navigate(spaceSettingsRoute("boost"));
            }} />
            <Button label={t("groupAsk.introDone")} variant="primary" data-testid="boost.intro.done" onClick={close} />
          </HStack>
        </VStack>
      </DialogBody>
    </Dialog>
  );
}
