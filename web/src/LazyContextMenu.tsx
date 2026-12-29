import { useState, type ComponentProps } from "react";
import { ContextMenu } from "@astryxdesign/core/ContextMenu";

type MenuProps = ComponentProps<typeof ContextMenu>;
type MenuItems = NonNullable<MenuProps["items"]>;
type LazyMenuProps = Omit<MenuProps, "items" | "menuContent"> & { items: () => MenuItems };

const noItems: MenuItems = [];

export function LazyContextMenu({ items, onContextMenuCapture, onTouchStartCapture, ...menu }: LazyMenuProps) {
  const [wanted, setWanted] = useState(false);
  return <ContextMenu
    {...menu}
    onContextMenuCapture={(event) => {
      setWanted(true);
      onContextMenuCapture?.(event);
    }}
    onTouchStartCapture={(event) => {
      setWanted(true);
      onTouchStartCapture?.(event);
    }}
    items={wanted ? items() : noItems}
  />;
}
