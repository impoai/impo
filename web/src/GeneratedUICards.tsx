import {
  memo,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from "react";
import { CheckboxInput } from "@astryxdesign/core/CheckboxInput";
import { Slider } from "@astryxdesign/core/Slider";
import { Divider } from "@astryxdesign/core/Divider";
import { Button, ErrorNotice, HStack, TextInput, VStack } from "./ui";
import { useAppearance } from "./appearance";
import {
  generatedUICards,
  resolveValue,
  uiActionMessage,
  type GeneratedUI,
  type Scalar,
  type Dynamic,
} from "./api/generated-ui";
import type { Part } from "./api/types";
import { gameDocument, gamePermissions } from "./generated-ui-sandbox";

const Game = memo(function Game({
  html,
  height,
  title,
}: {
  html: string;
  height: number;
  title: string;
}) {
  const { resolved } = useAppearance();
  const document = useMemo(
    () => gameDocument(html, resolved),
    [html, resolved],
  );
  return (
    <iframe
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

function Surface({
  card,
  disabled,
  onAction,
}: {
  card: GeneratedUI;
  disabled: boolean;
  onAction: (text: string) => void;
}) {
  const surface = card.surface!;
  const [data, setData] = useState(surface.data);
  const [local, setLocal] = useState<Record<string, Scalar>>({});
  const [error, setError] = useState<unknown>();
  const alive = useRef(true);
  useEffect(() => {
    alive.current = true;
    return () => {
      alive.current = false;
    };
  }, []);
  const value = <T extends Scalar>(id: string, v: Dynamic<T>): T =>
    (local[id] ?? resolveValue(v, data)) as T;
  function change(id: string, binding: Dynamic, v: Scalar) {
    if (disabled || !alive.current) return;
    if (typeof binding === "object")
      setData((current) => ({ ...current, [binding.path.slice(1)]: v }));
    else setLocal((current) => ({ ...current, [id]: v }));
    setError(undefined);
  }
  function render(id: string): ReactNode {
    const c = surface.components.get(id)!;
    switch (c.component) {
      case "Column":
        return (
          <VStack key={id} gap={4} className="generated-column">
            {c.children.map(render)}
          </VStack>
        );
      case "Row":
        return (
          <HStack
            key={id}
            gap={3}
            wrap="wrap"
            vAlign="center"
            className="generated-row"
          >
            {c.children.map(render)}
          </HStack>
        );
      case "Text":
        return (
          <p
            key={id}
            className={`generated-text generated-text-${c.variant ?? "body"}`}
            dir="auto"
            role={c.variant?.startsWith("h") ? "heading" : undefined}
            aria-level={
              c.variant?.startsWith("h")
                ? Number(c.variant.slice(1))
                : undefined
            }
          >
            {resolveValue(c.text, data)}
          </p>
        );
      case "Divider":
        return <Divider key={id} />;
      case "TextField":
        return (
          <TextInput
            key={id}
            label={resolveValue(c.label, data)}
            value={value(id, c.value)}
            autoComplete="off"
            isDisabled={disabled}
            onChange={(v) => {
              if (v.length <= 4000) change(id, c.value, v);
            }}
            width="100%"
          />
        );
      case "CheckBox":
        return (
          <CheckboxInput
            key={id}
            label={resolveValue(c.label, data)}
            value={value(id, c.value)}
            isDisabled={disabled}
            onChange={(v) => change(id, c.value, v)}
          />
        );
      case "Slider":
        return (
          <Slider
            key={id}
            label={resolveValue(c.label, data)}
            value={value(id, c.value)}
            min={c.min}
            max={c.max}
            step={Math.min(1, (c.max - c.min) / 100)}
            valueDisplay="text"
            width="100%"
            isDisabled={disabled}
            onChange={(v: number) => change(id, c.value, v)}
          />
        );
      case "Button": {
        const label = surface.components.get(c.child)!;
        return (
          <Button
            key={id}
            variant="primary"
            label={
              label.component === "Text"
                ? resolveValue(label.text, data)
                : c.action.event.name
            }
            isDisabled={disabled}
            onClick={() => {
              if (disabled || !alive.current) return;
              try {
                onAction(uiActionMessage(card, id, data));
                setError(undefined);
              } catch {
                setError(
                  new Error(
                    "These form values could not be sent. Shorten them and try again.",
                  ),
                );
              }
            }}
          />
        );
      }
      case "ImpoHTML":
        return (
          <Game
            key={id}
            html={c.html}
            height={c.height}
            title={`${card.title} — interactive content`}
          />
        );
    }
  }
  return (
    <>
      <VStack
        className="generated-viewport"
        gap={4}
        style={{ maxBlockSize: card.height }}
        tabIndex={0}
        role="region"
        aria-label={`${card.title} controls`}
      >
        {render("root")}
      </VStack>
      {!!error && <ErrorNotice error={error} />}
    </>
  );
}
export function GeneratedUICards({
  parts,
  disabled,
  onAction,
}: {
  parts?: Part[];
  disabled: boolean;
  onAction: (text: string) => void;
}) {
  const cards = useMemo(() => generatedUICards(parts), [parts]);
  return cards.map((card) => (
    <VStack
      as="section"
      key={card.surfaceId}
      gap={4}
      className="generated-card"
      aria-label={card.title}
      data-generated-ui={card.surfaceId}
    >
      <VStack gap={1}>
        <h3>{card.title}</h3>
        <p className="generated-summary">{card.summary}</p>
      </VStack>
      {card.surface ? (
        <Surface
          key={card.document}
          card={card}
          disabled={disabled}
          onAction={onAction}
        />
      ) : (
        <small>This interactive content is unavailable in this version.</small>
      )}
    </VStack>
  ));
}
