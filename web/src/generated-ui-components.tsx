import { t } from "./i18n/runtime";
import {
  memo,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
  type ComponentProps,
} from "react";
import type { ComponentSnapshot } from "@impoai/agenui-web";
import { CheckboxInput } from "@astryxdesign/core/CheckboxInput";
import { Slider } from "@astryxdesign/core/Slider";
import { Divider } from "@astryxdesign/core/Divider";
import { RadioList, RadioListItem } from "@astryxdesign/core/RadioList";
import {
  ToggleButton,
  ToggleButtonGroup,
} from "@astryxdesign/core/ToggleButton";
import { NumberInput } from "@astryxdesign/core/NumberInput";
import {
  Button,
  TextInput,
  TextArea,
  DateInput,
  DateTimeInput,
  TimeInput,
  VStack,
} from "./ui";
import type { Scalar } from "./api/generated-ui";
import { gameDocument, gamePermissions } from "./generated-ui-sandbox";
import { GeneratedIcon } from "./generated-ui-icons";
import { textStyle } from "./generated-ui-text-style";
import { GeneratedChart } from "./generated-ui-chart";
import {
  RichContent,
  GeneratedTable,
  GeneratedCarousel,
  GeneratedMedia,
} from "./generated-ui-content";
import { object, safeMediaURL } from "../../contracts/generated-ui/catalog";

export const scalarText = (value: unknown) =>
  typeof value === "string" ? value : "";
const Game = memo(function Game({
  html,
  height,
  title,
  theme,
}: {
  html: string;
  height: number;
  title: string;
  theme: "light" | "dark";
}) {
  const document = useMemo(() => gameDocument(html, theme), [html, theme]);
  const frame = useRef<HTMLIFrameElement>(null);
  const active = useRef(false);
  const visibility = (visible: boolean) => frame.current?.contentWindow?.postMessage({ type: "impo:widget-visibility", visible }, "*");
  useEffect(() => {
    active.current = true; visibility(true);
    return () => { active.current = false; visibility(false); };
  }, []);
  return (
    <iframe
      ref={frame}
      onLoad={() => visibility(active.current)}
      className="generated-game"
      title={title}
      height={height}
      sandbox="allow-scripts"
      allow={gamePermissions}
      referrerPolicy="no-referrer"
      srcDoc={document}
    />
  );
});

function Field({
  node,
  disabled,
  change,
}: {
  node: ComponentSnapshot;
  disabled: boolean;
  change: (value: Scalar) => void;
}) {
  // Keep typing synchronous while the native event queue updates bindings.
  const [draft, setDraft] = useState(scalarText(node.value));
  useEffect(() => setDraft(scalarText(node.value)), [node.value]);
  const update = (value: string) => {
    if (value.length <= 4000) {
      setDraft(value);
      change(value);
    }
  };
  let message =
    object(node.checks)?.result === false
      ? scalarText(object(node.checks)?.message) || t("generatedUiComponents.invalidInputFormat")
      : "";
  if (draft && typeof node.validationRegexp === "string") {
    try {
      const match = new RegExp(node.validationRegexp).exec(draft);
      if (!match || match.index !== 0 || match[0].length !== draft.length)
        message = t("generatedUiComponents.invalidInputFormat");
    } catch {
      /* Match the SDK: invalid patterns do not block editing. */
    }
  }
  const common = {
    label: scalarText(node.label),
    isDisabled: disabled,
    width: "100%",
    status: message ? { type: "error" as const, message } : undefined,
  };
  if (node.variant === "longText")
    return <TextArea {...common} value={draft} rows={3} onChange={update} />;
  if (node.variant === "number")
    return (
      <NumberInput
        {...common}
        value={draft === "" ? undefined : Number(draft)}
        onChange={(value) => update(value === undefined ? "" : String(value))}
      />
    );
  return (
    <TextInput
      {...common}
      type={node.variant === "obscured" ? "password" : "text"}
      label={scalarText(node.label)}
      value={draft}
      autoComplete="off"
      isDisabled={disabled}
      width="100%"
      onChange={update}
    />
  );
}

function Choice({
  node,
  disabled,
  change,
}: {
  node: ComponentSnapshot;
  disabled: boolean;
  change: (value: string[]) => void;
}) {
  const [query, setQuery] = useState("");
  const options = (
    (node.options as { label: string; value: string }[]) ?? []
  ).filter((option) =>
    option.label.toLocaleLowerCase().includes(query.toLocaleLowerCase()),
  );
  const [selected, setSelected] = useState<string[]>(
    Array.isArray(node.value) ? (node.value as string[]) : [],
  );
  useEffect(
    () =>
      setSelected(Array.isArray(node.value) ? (node.value as string[]) : []),
    [node.value],
  );
  const update = (value: string[]) => {
    setSelected(value);
    change(value);
  };
  const multiple = node.variant === "multipleSelection",
    label = scalarText(node.label) || t("generatedUiComponents.chooseOption");
  return (
    <VStack gap={2} style={{ width: "100%" }}>
      {node.filterable === true && (
        <TextInput
          label={t("generatedUiComponents.filterLabel", { label })}
          value={query}
          onChange={setQuery}
          isDisabled={disabled}
          width="100%"
        />
      )}
      {node.displayStyle === "chips" ? (
        multiple ? (
          <ToggleButtonGroup
            label={label}
            type="multiple"
            value={selected}
            onChange={update}
            isDisabled={disabled}
          >
            {options.map((option) => (
              <ToggleButton
                key={option.value}
                value={option.value}
                label={option.label}
              />
            ))}
          </ToggleButtonGroup>
        ) : (
          <ToggleButtonGroup
            label={label}
            type="single"
            value={selected[0] ?? null}
            onChange={(value) => update(value === null ? [] : [value])}
            isDisabled={disabled}
          >
            {options.map((option) => (
              <ToggleButton
                key={option.value}
                value={option.value}
                label={option.label}
              />
            ))}
          </ToggleButtonGroup>
        )
      ) : multiple ? (
        <VStack gap={2} role="group" aria-label={label}>
          <small>{label}</small>
          {options.map((option) => (
            <CheckboxInput
              key={option.value}
              label={option.label}
              value={selected.includes(option.value)}
              isDisabled={disabled}
              onChange={(checked) =>
                update(
                  checked
                    ? [...selected, option.value]
                    : selected.filter((value) => value !== option.value),
                )
              }
            />
          ))}
        </VStack>
      ) : (
        <RadioList
          label={label}
          value={selected[0] ?? ""}
          onChange={(value) => update([value])}
          isDisabled={disabled}
        >
          {options.map((option) => (
            <RadioListItem
              key={option.value}
              value={option.value}
              label={option.label}
            />
          ))}
        </RadioList>
      )}
      {!options.length && <small role="status">{t("generatedUiComponents.noMatchingOptions")}</small>}
    </VStack>
  );
}

function DateField({
  node,
  disabled,
  change,
}: {
  node: ComponentSnapshot;
  disabled: boolean;
  change: (value: string) => void;
}) {
  const [value, setValue] = useState(scalarText(node.value));
  useEffect(() => setValue(scalarText(node.value)), [node.value]);
  const update = (next: string) => {
    setValue(next);
    change(next);
  };
  const common = {
    label: scalarText(node.label) || t("generatedUiComponents.dateTime"),
    isDisabled: disabled,
    width: "100%",
  };
  if (node.enableDate && node.enableTime)
    return (
      <DateTimeInput
        {...common}
        value={value}
        onChange={update}
        min={
          (scalarText(node.min) || undefined) as ComponentProps<
            typeof DateTimeInput
          >["min"]
        }
        max={
          (scalarText(node.max) || undefined) as ComponentProps<
            typeof DateTimeInput
          >["max"]
        }
      />
    );
  if (node.enableTime)
    return (
      <TimeInput
        {...common}
        label={scalarText(node.label) || t("tasks.time")}
        value={value}
        onChange={update}
        min={
          (scalarText(node.min) || undefined) as ComponentProps<
            typeof TimeInput
          >["min"]
        }
        max={
          (scalarText(node.max) || undefined) as ComponentProps<
            typeof TimeInput
          >["max"]
        }
      />
    );
  return (
    <DateInput
      {...common}
      label={scalarText(node.label) || t("generatedUiComponents.date")}
      value={(value || undefined) as ComponentProps<typeof DateInput>["value"]}
      onChange={(next) => update(next ?? "")}
      min={
        (scalarText(node.min) || undefined) as ComponentProps<
          typeof DateInput
        >["min"]
      }
      max={
        (scalarText(node.max) || undefined) as ComponentProps<
          typeof DateInput
        >["max"]
      }
      hasClear
    />
  );
}

/** Both intrinsic measurement and the live surface use the same Astryx views. */
export function GeneratedControl({
  node,
  label,
  disabled = false,
  theme = "light",
  title = t("generatedUiComponents.interactiveContent"),
  change = () => {},
  action = () => {},
  measuring = false,
  children,
}: {
  node: ComponentSnapshot;
  label?: string;
  disabled?: boolean;
  theme?: "light" | "dark";
  title?: string;
  change?: (value: Scalar | string[]) => void;
  action?: () => void;
  measuring?: boolean;
  children?: ReactNode;
}) {
  switch (node.component) {
    case "Text": {
      const variant = scalarText(node.variant),
        heading = /^h[1-5]$/.test(variant);
      return (
        <p
          className={`generated-text generated-text-${variant || "body"}`}
          dir="auto"
          role={heading ? "heading" : undefined}
          aria-level={heading ? Number(variant.slice(1)) : undefined}
          style={textStyle(node.styles ?? {})}
        >
          {scalarText(node.text)}
        </p>
      );
    }
    case "Divider":
      return (
        <Divider
          orientation={node.axis === "vertical" ? "vertical" : "horizontal"}
        />
      );
    case "Image":
      return (
        <img
          src={!measuring && safeMediaURL(node.url) ? node.url : undefined}
          alt={scalarText(node.description)}
          referrerPolicy="no-referrer"
          style={{
            width: "100%",
            height: "100%",
            objectFit: (node.fit === "scaleDown"
              ? "scale-down"
              : scalarText(node.fit) || "fill") as "fill",
          }}
        />
      );
    case "Icon":
      return (
        <GeneratedIcon
          name={node.name}
          label={scalarText(object(node.accessibility)?.label) || undefined}
        />
      );
    case "RichText":
      return (
        <RichContent
          text={scalarText(node.text)}
          links={node.linksEnable !== false}
        />
      );
    case "Table":
      return <GeneratedTable node={node} />;
    case "Chart":
      return <GeneratedChart node={node} />;
    case "Carousel":
      return <GeneratedCarousel node={node} measuring={measuring} />;
    case "Video":
    case "AudioPlayer":
      return <GeneratedMedia node={node} measuring={measuring} />;
    case "ChoicePicker":
      return <Choice node={node} disabled={disabled} change={change} />;
    case "DateTimeInput":
      return <DateField node={node} disabled={disabled} change={change} />;
    case "TextField":
      return <Field node={node} disabled={disabled} change={change} />;
    case "CheckBox":
      return (
        <CheckboxInput
          label={scalarText(node.label)}
          value={node.value === true}
          isDisabled={disabled}
          onChange={change}
        />
      );
    case "Slider": {
      const min = Number(node.min ?? 0),
        max = Number(node.max);
      return (
        <Slider
          label={scalarText(node.label)}
          value={Number(node.value)}
          min={min}
          max={max}
          step={Math.min(1, (max - min) / 100)}
          valueDisplay="text"
          width="100%"
          isDisabled={disabled}
          onChange={(value: number) => change(value)}
        />
      );
    }
    case "Button":
      return (
        <Button
          variant={node.variant === "borderless" ? "ghost" : "primary"}
          label={label ?? t("settings.continue")}
          isDisabled={disabled || object(node.checks)?.result === false}
          onClick={action}
          style={{ width: "100%", height: "100%" }}
        >
          {children}
        </Button>
      );
    case "ImpoHTML":
      return measuring ? null : (
        <Game
          html={scalarText(node.html)}
          height={Number(node.height)}
          title={title}
          theme={theme}
        />
      );
    default:
      return null;
  }
}
