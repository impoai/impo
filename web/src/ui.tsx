import { t, interfaceLanguage } from "./i18n/runtime";
import { useMenuCount, useSidebarControl } from "./AppSidebar";
import { badgeText, controlMarkLabel } from "./read-state-logic";
import { ImpoMark } from "./ImpoMark";
import { macDesktop, useNativeConfirm } from "./desktop-chrome";
import { createContext, useContext, useState, type ReactNode, type ComponentProps } from "react";
import { useLocation, useNavigate } from "react-router";
import {
  ArrowLeft,
  ChevronRight,
  Menu,
  Pencil,
  Settings2,
} from "lucide-react";
import type { LucideIcon } from "lucide-react";
import { Button as AstryxButton } from "@astryxdesign/core/Button";
import {
  Dialog as AstryxDialog,
  DialogHeader,
} from "@astryxdesign/core/Dialog";
import { VStack, HStack } from "@astryxdesign/core/Layout";
import {
  TimeInput as AstryxTimeInput,
  type TimeInputProps,
} from "@astryxdesign/core/TimeInput";
import {
  DateTimeInput as AstryxDateTimeInput,
  type DateTimeInputProps,
} from "@astryxdesign/core/DateTimeInput";
export { DialogHeader, VStack, HStack };
// Secondary icon actions share one appearance across every Web/Desktop page.
// Astryx retains sizing, keyboard focus, loading and disabled behavior.
export function Button({
  variant,
  isIconOnly,
  className,
  ...props
}: ComponentProps<typeof AstryxButton>) {
  const tip = props.tooltip ?? (isIconOnly ? props.label : undefined);
  return (
    <AstryxButton
      {...props}
      {...(macDesktop ? { tooltip: undefined, ...({ title: tip } as object) } : { tooltip: tip })}
      isIconOnly={isIconOnly}
      className={isIconOnly ? className : ["impo-text-button", className].filter(Boolean).join(" ")}
      variant={isIconOnly && variant === "ghost" ? "toolbar" : variant}
    />
  );
}
export function Dialog(props: ComponentProps<typeof AstryxDialog>) {
  return <AstryxDialog maxHeight="90dvh" {...props} />;
}
export function DialogFooter(props: ComponentProps<typeof HStack>) {
  return (
    <HStack
      padding={4}
      gap={2}
      hAlign="end"
      wrap="wrap"
      {...props}
      className="dialog-footer"
    />
  );
}
export function DialogBody({
  className = "",
  ...props
}: ComponentProps<typeof VStack>) {
  return (
    <VStack
      padding={4}
      gap={4}
      {...props}
      className={`dialog-body ${className}`}
    />
  );
}
export { TextInput } from "@astryxdesign/core/TextInput";
export { DateInput, type DateInputProps } from "@astryxdesign/core/DateInput";
export { TextArea } from "@astryxdesign/core/TextArea";
export { Switch } from "@astryxdesign/core/Switch";
export {
  SegmentedControl,
  SegmentedControlItem,
} from "@astryxdesign/core/SegmentedControl";
export { CheckboxInput } from "@astryxdesign/core/CheckboxInput";
export { CheckboxList, CheckboxListItem } from "@astryxdesign/core/CheckboxList";
export { Selector as Select } from "@astryxdesign/core/Selector";
// Keep protocol strings at the client boundary; Astryx owns the controls and states.
export function TimeInput({
  value,
  onChange,
  ...props
}: Omit<TimeInputProps, "value" | "onChange" | "changeAction"> & {
  value: string;
  onChange: (value: string) => void;
}) {
  return (
    <AstryxTimeInput
      hourFormat="24h"
      {...props}
      value={(value || undefined) as TimeInputProps["value"]}
      onChange={(next) => onChange(next ?? "")}
    />
  );
}
export function DateTimeInput({
  value,
  onChange,
  ...props
}: Omit<DateTimeInputProps, "value" | "onChange" | "changeAction"> & {
  value: string;
  onChange: (value: string) => void;
}) {
  return (
    <AstryxDateTimeInput
      hourFormat="24h"
      {...props}
      value={(value || undefined) as DateTimeInputProps["value"]}
      onChange={(next) => onChange(next ?? "")}
    />
  );
}
export { Text, Heading } from "@astryxdesign/core/Text";
export {
  Layout,
  LayoutContent,
  LayoutPanel,
  StackItem,
} from "@astryxdesign/core/Layout";
export function ErrorNotice({
  error,
  retry,
}: {
  error: unknown;
  retry?: () => void;
}) {
  return (
    <HStack className="notice error" gap={3} role="alert" wrap="wrap">
      <p>{error instanceof Error ? error.message : String(error)}</p>
      {retry && <Button label={t("app.tryAgain")} onClick={retry} />}
    </HStack>
  );
}
export function Loading({ label = t("settings.loading") }: { label?: string }) {
  return (
    <VStack padding={6} role="status" className="loading">
      <ImpoMark animated />
      <p>{label}</p>
    </VStack>
  );
}
/** Study empty state: left-aligned secondary icon, title, muted line and an optional action. */
export function Empty({
  title,
  body,
  icon: Icon,
  children,
}: {
  title: string;
  body: string;
  icon?: LucideIcon;
  children?: ReactNode;
}) {
  return (
    <VStack className="empty" gap={5} hAlign="start">
      {Icon ? (
        <Icon className="empty-icon" strokeWidth={1.5} aria-hidden="true" />
      ) : (
        <ImpoMark />
      )}
      <h2>{title}</h2>
      <p>{body}</p>
      {children}
    </VStack>
  );
}
/** Pages reached from the sidebar's first group open Conversations; every other page goes back. */
const topLevel = ["/", "/location", "/feed", "/gadgets", "/rewind"];
export const GroupTabHeader = createContext(false);
/** Study toolbar: leading menu or back control, centred title and a trailing settings action. */
export function TopBar({
  title,
  control,
  onBack,
  trailing,
  space,
}: {
  title: ReactNode;
  /**
   * A control in the bar's centre in place of the title: Main Chat's switch, which takes the room between the
   * buttons and places itself there (contracts/family-everyday.md, The switch's layout).
   */
  control?: ReactNode;
  onBack?: () => void;
  trailing?: ReactNode;
  /** The open Family's name under the title (contracts/family-everyday.md); absent in Personal. */
  space?: string;
}) {
  const { pathname, key } = useLocation();
  const navigate = useNavigate();
  const sidebar = useSidebarControl();
  const path = pathname.replace(/\/$/, "") || "/";
  const root = !onBack && topLevel.includes(path) && !(sidebar?.columns && path === "/gadgets") && !sidebar?.noMenu;
  const menuMark = useMenuCount();
  const groupHeader = useContext(GroupTabHeader);
  if (groupHeader && !onBack) {
    return trailing ? <HStack gap={2} hAlign="end" paddingInline={4}>{trailing}</HStack> : null;
  }
  return (
    <HStack className="top-bar" hAlign="between" vAlign="center" gap={control ? 0 : 3}>
      {root && sidebar && !sidebar.pageButton ? (
        <span className="top-bar-spacer" aria-hidden />
      ) : root ? (
        <span className="button-mark">
          <Button
            label={controlMarkLabel(sidebar?.label ?? t("ui.openTasks"), menuMark)}
            icon={<Menu />}
            isIconOnly
            variant="ghost"
            onClick={() => (sidebar ? sidebar.toggle() : navigate("/tasks"))}
          />
          {typeof menuMark === "number" ? (
            <span className="sidebar-item-count" aria-hidden data-testid="sidebar-button-count">
              {badgeText(menuMark)}
            </span>
          ) : menuMark === "dot" ? (
            <span className="sidebar-item-dot" aria-hidden data-testid="sidebar-button-dot" />
          ) : null}
        </span>
      ) : (
        <Button
          label={t("ui.back")}
          icon={<ArrowLeft />}
          isIconOnly
          variant="ghost"
          onClick={
            onBack ?? (() => (key === "default" ? navigate("/") : navigate(-1)))
          }
        />
      )}
      {control ?? (
        <HStack className="top-bar-title" data-agent={typeof title !== "string" || undefined} gap={2} vAlign="center" hAlign="center">
          {typeof title === "string" && space ? (
            <VStack gap={0} hAlign="center" className="top-bar-heading">
              <h1 title={title}>{title}</h1>
              <small className="top-bar-space" data-testid="top-bar-space">
                {space}
              </small>
            </VStack>
          ) : typeof title === "string" ? (
            <h1 title={title}>{title}</h1>
          ) : (
            title
          )}
        </HStack>
      )}
      {trailing === undefined ? (
        <Button
          label={t("app.settings")}
          icon={<Settings2 />}
          isIconOnly
          variant="ghost"
          onClick={() => navigate("/settings")}
        />
      ) : (
        <HStack className="top-bar-trailing" gap={1} vAlign="center" hAlign="end">
          {trailing}
        </HStack>
      )}
    </HStack>
  );
}
/** Uppercase kicker above a group of rows or a page title. */
export function Eyebrow({ children }: { children: ReactNode }) {
  return <p className="eyebrow">{children}</p>;
}
export function EditBadge() {
  return <span className="edit-badge" aria-hidden="true"><Pencil /></span>;
}
/** Page opening: optional eyebrow, a medium-weight title and a muted line. */
export function PageHeading({
  title,
  eyebrow,
  description,
  actions,
}: {
  title: string;
  eyebrow?: string;
  description?: string;
  actions?: ReactNode;
}) {
  return (
    <HStack
      className="page-heading"
      hAlign="between"
      vAlign="end"
      gap={4}
      wrap="wrap"
    >
      <VStack gap={2}>
        {eyebrow && <Eyebrow>{eyebrow}</Eyebrow>}
        <h2 className="page-title">{title}</h2>
        {description && <p className="lede">{description}</p>}
      </VStack>
      {actions}
    </HStack>
  );
}
/** Study list row: secondary icon, title with an optional muted line, then a chevron. */
export function Row({
  title,
  detail,
  icon: Icon,
  href,
  onClick,
  end,
}: {
  title: ReactNode;
  detail?: ReactNode;
  icon?: LucideIcon;
  href?: string;
  onClick?: () => void;
  end?: ReactNode;
}) {
  const navigate = useNavigate();
  const content = (
    <HStack gap={3} vAlign="center" className="row-inner">
      {Icon && <Icon className="row-icon" strokeWidth={1.5} />}
      <VStack gap={1} className="grow">
        <span className="row-title">{title}</span>
        {detail && <small className="row-detail">{detail}</small>}
      </VStack>
      {end ?? <ChevronRight className="row-chevron" strokeWidth={1.5} />}
    </HStack>
  );
  if (href?.startsWith("/"))
    return (
      <a
        className="row"
        href={`/app${href}`}
        onClick={(event) => {
          if (event.button || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
          event.preventDefault();
          onClick?.();
          navigate(href);
        }}
      >
        {content}
      </a>
    );
  return (
    <button type="button" className="row" onClick={onClick}>
      {content}
    </button>
  );
}
/** The unchanged Rewind artwork: green arrow around the full-colour Impo symbol. */
export function RewindMark({ size = 28 }: { size?: number }) {
  return (
    <img
      className="rewind-mark"
      src="/app/assets/rewind-mark.png"
      width={size}
      height={size}
      alt=""
      aria-hidden="true"
    />
  );
}
export function Page({
  title,
  topTitle,
  eyebrow,
  description,
  children,
  actions,
  trailing,
  onBack,
  space,
}: {
  title: string;
  topTitle?: string;
  eyebrow?: string;
  description?: string;
  children: ReactNode;
  actions?: ReactNode;
  trailing?: ReactNode;
  onBack?: () => void;
  /** The open Family's name under the top bar's title. */
  space?: string;
}) {
  return (
    <>
      <TopBar title={topTitle ?? title} trailing={trailing} onBack={onBack} space={space} />
      <VStack className="page" gap={6}>
        <PageHeading
          title={title}
          eyebrow={eyebrow}
          description={description}
          actions={actions}
        />
        {children}
      </VStack>
    </>
  );
}
export function Confirm({
  title,
  description,
  label = t("ui.delete"),
  triggerLabel,
  cancelLabel,
  icon,
  triggerVariant = "ghost",
  triggerSize,
  triggerClassName,
  isDisabled,
  action,
  children,
  native,
}: {
  title: string;
  description: ReactNode;
  label?: string;
  triggerLabel?: string;
  cancelLabel?: string;
  icon?: ComponentProps<typeof Button>["icon"];
  triggerVariant?: ComponentProps<typeof Button>["variant"];
  triggerSize?: ComponentProps<typeof Button>["size"];
  triggerClassName?: string;
  isDisabled?: boolean;
  action: () => Promise<unknown>;
  children?: ReactNode;
  native?: boolean;
}) {
  const [open, setOpen] = useState(false);
  return (
    <>
      <Button
        label={triggerLabel ?? label}
        icon={icon}
        isIconOnly={!!icon}
        tooltip={icon ? triggerLabel ?? label : undefined}
        variant={triggerVariant}
        size={triggerSize}
        className={triggerClassName}
        isDisabled={isDisabled}
        onClick={() => setOpen(true)}
      />
      <ConfirmDialog open={open} onOpenChange={setOpen} title={title} description={description} label={label} cancelLabel={cancelLabel}
        action={action} native={native}>
        {children}
      </ConfirmDialog>
    </>
  );
}
export function ConfirmDialog({
  open,
  onOpenChange,
  title,
  description,
  label = t("ui.delete"),
  cancelLabel = t("settings.cancel"),
  action,
  children,
  native = true,
  destructive = true,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  title: string;
  description: ReactNode;
  label?: string;
  cancelLabel?: string;
  action: () => Promise<unknown>;
  children?: ReactNode;
  native?: boolean;
  destructive?: boolean;
}) {
  const [error, setError] = useState<unknown>();
  const [busy, setBusy] = useState(false);
  const [shown, setShown] = useState(open);
  if (shown !== open) {
    setShown(open);
    if (open) setError(undefined);
  }
  const system = macDesktop && native && typeof description === "string" && !children;
  useNativeConfirm(system && open, { title, detail: typeof description === "string" ? description : undefined, confirm: label }, action, () => onOpenChange(false));
  if (system) return null;
  return (
    <Dialog
      isOpen={open}
      onOpenChange={(v) => !busy && onOpenChange(v)}
      purpose="form"
    >
      <DialogHeader title={title} onOpenChange={(v) => !busy && onOpenChange(v)} />
      <DialogBody>
        {typeof description === "string" ? <p>{description}</p> : description}
        {children}
        {!!error && <ErrorNotice error={error} />}
        <HStack hAlign="end" gap={2}>
          <Button
            label={cancelLabel}
            isDisabled={busy}
            onClick={() => onOpenChange(false)}
          />
          <Button
            label={label}
            variant={destructive ? "destructive" : "primary"}
            isLoading={busy}
            onClick={async () => {
              setBusy(true);
              try {
                await action();
                onOpenChange(false);
              } catch (e) {
                setError(e);
              } finally {
                setBusy(false);
              }
            }}
          />
        </HStack>
      </DialogBody>
    </Dialog>
  );
}
export const dateTime = (value: string) =>
  new Date(value).toLocaleString(interfaceLanguage(), {
    dateStyle: "medium",
    timeStyle: "short",
  });
export const humanStatus = (value: string) => value.replaceAll("_", " ");
