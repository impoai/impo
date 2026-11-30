import { gadgetLocationLabel } from "./gadget-location";
import type { Gadget } from "./api/types";
import { Item } from "@astryxdesign/core/Item";
import { HStack } from "@astryxdesign/core/Layout";
import { Waypoints } from "lucide-react";
import { useNavigate } from "react-router";
import { gadgetPage } from "./gadget-navigation";
import { gadgetStatus } from "./family-places";

/** One focusable target owns the whole row, including its icon and status. */
export function FamilyGadgetRow({
  gadget,
}: {
  gadget: Pick<Gadget, "pairingId" | "name" | "online" | "location">;
}) {
  const navigate = useNavigate();
  const open = () => {
    const page = gadgetPage(gadget.pairingId, true);
    navigate(page.pathname, { state: page.state });
  };
  return (
    <Item
      className="family-row"
      role="button"
      tabIndex={0}
      label={gadget.name}
      description={[gadgetStatus(gadget.online), gadgetLocationLabel(gadget.location)].filter(Boolean).join(" · ")}
      startContent={
        <HStack
          className="family-gadget-icon"
          hAlign="center"
          vAlign="center"
          aria-hidden
        >
          <Waypoints strokeWidth={1.75} />
        </HStack>
      }
      onClick={open}
      onKeyDown={(event) => {
        if (event.key !== "Enter" && event.key !== " ") return;
        event.preventDefault();
        if (!event.repeat) open();
      }}
      data-family-gadget={gadget.pairingId}
      data-testid="family-location-gadget"
    />
  );
}
