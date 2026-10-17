import { ImpoMark } from "./ImpoMark";
import { useState, type ReactNode, type ComponentProps } from "react";
import { useLocation, useNavigate } from "react-router";
import {
  ArrowLeft,
  ChevronRight,
  Menu,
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
  ...props
}: ComponentProps<typeof AstryxButton>) {
  return (
    <AstryxButton
      {...props}
      tooltip={props.tooltip ?? (isIconOnly ? props.label : undefined)}
      isIconOnly={isIconOnly}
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
export { CheckboxInput } from "@astryxdesign/core/CheckboxInput";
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
      {retry && <Button label="Try again" onClick={retry} />}
    </HStack>
  );
}
export function Loading({ label = "Loading…" }: { label?: string }) {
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
const topLevel = ["/", "/feed", "/gadgets", "/rewind"];
/** Study toolbar: leading menu or back control, centred title and a trailing settings action. */
export function TopBar({
  title,
  onBack,
  trailing,
}: {
  title: ReactNode;
  onBack?: () => void;
  trailing?: ReactNode;
}) {
  const { pathname, key } = useLocation();
  const navigate = useNavigate();
  const root = !onBack && topLevel.includes(pathname.replace(/\/$/, "") || "/");
  return (
    <HStack className="top-bar" hAlign="between" vAlign="center" gap={3}>
      {root ? (
        <Button
          label="Open conversations"
          icon={<Menu />}
          isIconOnly
          variant="ghost"
          onClick={() => navigate("/tasks")}
        />
      ) : (
        <Button
          label="Back"
          icon={<ArrowLeft />}
          isIconOnly
          variant="ghost"
          onClick={
            onBack ?? (() => (key === "default" ? navigate("/") : navigate(-1)))
          }
        />
      )}
      <HStack className="top-bar-title" gap={2} vAlign="center" hAlign="center">
        {typeof title === "string" ? <h1 title={title}>{title}</h1> : title}
      </HStack>
      {trailing === undefined ? (
        <Button
          label="Settings"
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
/** The unchanged Rewind artwork: orange arrow around the full-colour Impo symbol. */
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
}: {
  title: string;
  topTitle?: string;
  eyebrow?: string;
  description?: string;
  children: ReactNode;
  actions?: ReactNode;
  trailing?: ReactNode;
  onBack?: () => void;
}) {
  return (
    <>
      <TopBar title={topTitle ?? title} trailing={trailing} onBack={onBack} />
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
  label = "Delete",
  icon,
  triggerVariant = "ghost",
  action,
  children,
}: {
  title: string;
  description: string;
  label?: string;
  icon?: ComponentProps<typeof Button>["icon"];
  triggerVariant?: ComponentProps<typeof Button>["variant"];
  action: () => Promise<unknown>;
  children?: ReactNode;
}) {
  const [open, setOpen] = useState(false);
  const [error, setError] = useState<unknown>();
  const [busy, setBusy] = useState(false);
  return (
    <>
      <Button
        label={label}
        icon={icon}
        isIconOnly={!!icon}
        tooltip={icon ? label : undefined}
        variant={triggerVariant}
        onClick={() => {
          setError(undefined);
          setOpen(true);
        }}
      />
      <Dialog
        isOpen={open}
        onOpenChange={(v) => !busy && setOpen(v)}
        purpose="form"
      >
        <DialogHeader title={title} onOpenChange={(v) => !busy && setOpen(v)} />
        <DialogBody>
          <p>{description}</p>
          {children}
          {!!error && <ErrorNotice error={error} />}
          <HStack hAlign="end" gap={2}>
            <Button
              label="Cancel"
              isDisabled={busy}
              onClick={() => setOpen(false)}
            />
            <Button
              label={label}
              variant="destructive"
              isLoading={busy}
              onClick={async () => {
                setBusy(true);
                try {
                  await action();
                  setOpen(false);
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
    </>
  );
}
export const dateTime = (value: string) =>
  new Date(value).toLocaleString(undefined, {
    dateStyle: "medium",
    timeStyle: "short",
  });
export const humanStatus = (value: string) => value.replaceAll("_", " ");
