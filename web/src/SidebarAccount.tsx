import { useState } from "react";
import { useUser } from "@clerk/react";
import { Tooltip } from "@astryxdesign/core/Tooltip";
import { Settings2, Smartphone, User } from "lucide-react";
import { useSession } from "./session";

/** The signed-in person's photo, or the first letter of their name when they have none. */
export function AccountAvatar({
  name,
  size = 26,
}: {
  name: string;
  size?: number;
}) {
  const { fixture } = useSession();
  // The local fixture runs without Clerk.
  return fixture ? (
    <Initial name={name} size={size} />
  ) : (
    <ClerkAvatar name={name} size={size} />
  );
}

function ClerkAvatar({ name, size }: { name: string; size: number }) {
  const { user } = useUser();
  const [broken, setBroken] = useState(false);
  if (user?.hasImage && user.imageUrl && !broken)
    return (
      <img
        className="account-avatar"
        src={user.imageUrl}
        alt=""
        width={size}
        height={size}
        onError={() => setBroken(true)}
      />
    );
  return <Initial name={name || user?.firstName || ""} size={size} />;
}

function Initial({ name, size }: { name: string; size: number }) {
  const letter = [...name.trim()][0]?.toUpperCase();
  return (
    <span
      className="account-avatar account-avatar-initial"
      style={{ width: size, height: size, fontSize: Math.round(size * 0.46) }}
      aria-hidden="true"
    >
      {letter ?? <User />}
    </span>
  );
}

/**
 * The sidebar's last row: who is signed in, the phone apps' QR codes, and Settings.
 * Collapsed, it stacks the two buttons above the photo.
 */
export function SidebarAccount({
  name,
  collapsed,
  settingsOpen,
  openPhoneApps,
  openSettings,
}: {
  name: string;
  collapsed: boolean;
  settingsOpen: boolean;
  openPhoneApps: () => void;
  openSettings: () => void;
}) {
  const placement = collapsed ? "end" : "above";
  const buttons = (
    <>
      <Tooltip content="Impo on your phone" placement={placement} delay={150}>
        <button
          type="button"
          className="sidebar-icon-button"
          aria-label="Impo on your phone"
          onClick={openPhoneApps}
        >
          <Smartphone strokeWidth={1.75} />
        </button>
      </Tooltip>
      <Tooltip content="Settings" placement={placement} delay={150}>
        <button
          type="button"
          className="sidebar-icon-button"
          aria-label="Settings"
          aria-current={settingsOpen ? "page" : undefined}
          onClick={openSettings}
        >
          <Settings2 strokeWidth={1.75} />
        </button>
      </Tooltip>
    </>
  );
  if (collapsed)
    return (
      <>
        {buttons}
        <span className="sidebar-account-photo" title={name || undefined}>
          <AccountAvatar name={name} size={24} />
        </span>
      </>
    );
  return (
    <div className="sidebar-account">
      <AccountAvatar name={name} />
      <span className="sidebar-account-name">{name}</span>
      {buttons}
    </div>
  );
}
