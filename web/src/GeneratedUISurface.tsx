import { t } from "./i18n/runtime";
import {
  useEffect,
  useRef,
  useState,
  type ReactNode,
  type CSSProperties,
} from "react";
import {
  ErrorNotice,
  VStack,
  Button,
  Dialog,
  DialogHeader,
  DialogBody,
  SegmentedControl,
  SegmentedControlItem,
} from "./ui";
import { useTabResources } from "./retained-tab-resources";
import { useAppearance } from "./appearance";
import { componentDefinition, type GeneratedUI } from "./api/generated-ui";
import { object, safeMediaURL } from "../../contracts/generated-ui/catalog";
import { acquireGeneratedRuntime } from "./generated-ui-runtime";
import { GeneratedControl } from "./generated-ui-components";
import {
  buttonLabel,
  layoutNumber,
  openGeneratedSession,
  widgetMaxHeight,
  type GeneratedSession,
  type Nodes,
} from "./generated-ui-session";

export default function GeneratedUISurface({
  card,
  disabled,
  onAction,
}: {
  card: GeneratedUI;
  disabled: boolean;
  onAction: (text: string) => void;
}) {
  const resources = useTabResources();
  const resourceKey = useRef({});
  const active = useRef(false);
  const signature = useRef<readonly unknown[]>(undefined);
  const snapshot = useRef<Nodes>(new Map());
  const host = useRef<HTMLElement>(null);
  const session = useRef<GeneratedSession>(undefined);
  const lease =
    useRef<Awaited<ReturnType<typeof acquireGeneratedRuntime>>>(undefined);
  const latest = useRef({ disabled, onAction });
  latest.current = { disabled, onAction };
  const { resolved } = useAppearance();
  const theme = useRef(resolved);
  theme.current = resolved;
  const [nodes, setNodes] = useState<Nodes>(new Map());
  const [error, setError] = useState<unknown>();
  const [attempt, setAttempt] = useState(0);
  const [tabs, setTabs] = useState<Record<string, string>>({});
  const [modals, setModals] = useState<Record<string, boolean>>({});
  useEffect(() => {
    let alive = true;
    active.current = true;
    let observer: ResizeObserver | undefined;
    const dispose = () => {
      session.current?.dispose();
      session.current = undefined;
      lease.current?.release();
      lease.current = undefined;
      signature.current = undefined;
    };
    const connect = () => {
      const current = session.current;
      if (!current || !host.current) return;
      lease.current?.theme(theme.current);
      current.resize(host.current.clientWidth);
      setNodes(snapshot.current);
      observer = new ResizeObserver(() => current.resize(host.current?.clientWidth ?? 0));
      observer.observe(host.current);
    };
    const identity = [card.document, card.surfaceId, attempt];
    if (!signature.current?.every((value, index) => value === identity[index])) dispose();
    resources?.attach(resourceKey.current, dispose);
    if (session.current) connect();
    else {
      setError(undefined);
      setNodes(new Map());
      acquireGeneratedRuntime().then((value) => {
        if (!alive) { value.release(); return; }
        lease.current = value;
        value.theme(theme.current);
        try {
          session.current = openGeneratedSession(value.runtime, card, {
            width: host.current!.clientWidth,
            disabled: () => !active.current || latest.current.disabled,
            update: (value) => {
              snapshot.current = value;
              if (active.current) setNodes(value);
            },
            action: (text) => { if (active.current) latest.current.onAction(text); },
            openURL: (url) => {
              if (!active.current || !safeMediaURL(url)) return;
              if (window.impoDesktop) void window.impoDesktop.openExternal(url).catch((error) => { if (active.current) setError(error); });
              else window.open(url, "_blank", "noopener,noreferrer");
            },
            error: (value) => { if (active.current) setError(value); },
          });
          signature.current = identity;
          connect();
        } catch (error) { dispose(); setError(error); }
      }).catch(() => {
        if (alive) setError(new Error(t("generatedUISurface.thisInteractiveContentCouldNot")));
      });
    }
    return () => {
      alive = false;
      active.current = false;
      observer?.disconnect();
      if (resources) resources.detach(resourceKey.current);
      else dispose();
    };
    // Keep the complete idle AGenUI model across Activity disconnect/reconnect.
    // The tab owner disposes it on account replacement or permanent card removal.
  }, [card.document, card.surfaceId, attempt, resources]);
  useEffect(() => {
    lease.current?.theme(resolved);
  }, [resolved]);

  function render(id: string, depth = 0, resetPosition = false): ReactNode {
    const node = nodes.get(id);
    if (!node || depth > 12 || !componentDefinition(card, id)) return null;
    const styles = node.styles ?? {};
    const container = ["Column", "Row", "List", "Card"].includes(
      node.component,
    );
    const children = Array.isArray(node.children) ? node.children : [];
    const label =
      node.component === "Button" ? buttonLabel(nodes, id) : undefined;
    const paint: CSSProperties = {
      background:
        typeof styles["background-color"] === "string"
          ? styles["background-color"]
          : undefined,
      borderColor:
        typeof styles["border-color"] === "string"
          ? styles["border-color"]
          : undefined,
      borderRadius: layoutNumber(styles["border-radius"]),
      borderWidth: layoutNumber(styles["border-width"]),
      borderStyle: "solid",
      color: typeof styles.color === "string" ? styles.color : undefined,
      opacity: typeof styles.opacity === "number" ? styles.opacity : undefined,
      visibility: styles.visibility === "hidden" ? "hidden" : undefined,
      display: styles.display === "none" ? "none" : undefined,
      overflow:
        styles.overflow === "scroll"
          ? "auto"
          : styles.overflow === "hidden"
            ? "hidden"
            : undefined,
    };
    let content: ReactNode;
    if (node.component === "Tabs") {
      const items = node.tabs as { title: string; child: string }[];
      const selected = tabs[id] ?? items[0]?.child;
      content = (
        <VStack gap={0} style={{ width: "100%", height: "100%" }}>
          <VStack gap={0} style={{ minHeight: 48 }}>
            <SegmentedControl
              label={t("personalBrowser.tabs")}
              value={selected}
              onChange={(value) =>
                setTabs((previous) => ({ ...previous, [id]: value }))
              }
              layout="fill"
            >
              {items.map((tab) => (
                <SegmentedControlItem
                  key={tab.child}
                  value={tab.child}
                  label={tab.title}
                />
              ))}
            </SegmentedControl>
          </VStack>
          <VStack
            gap={0}
            role="region"
            aria-label={items.find((tab) => tab.child === selected)?.title}
            style={{
              position: "relative",
              flex: 1,
              minHeight: 0,
              overflow: "auto",
            }}
          >
            {render(selected, depth + 1, true)}
          </VStack>
        </VStack>
      );
    } else if (node.component === "Modal") {
      const trigger = String(node.trigger),
        body = String(node.content),
        triggerNode = nodes.get(trigger);
      const triggerLabel =
        triggerNode?.component === "Button"
          ? buttonLabel(nodes, trigger)
          : String(triggerNode?.text ?? t("generatedUISurface.openDetails"));
      content = (
        <>
          <Button
            label={triggerLabel}
            variant="secondary"
            onClick={() =>
              setModals((previous) => ({ ...previous, [id]: true }))
            }
          />
          <Dialog
            isOpen={!!modals[id]}
            onOpenChange={(open) =>
              setModals((previous) => ({ ...previous, [id]: open }))
            }
            width={`calc(${Math.max(280, layoutNumber(nodes.get(body)?.styles?.width))}px + var(--spacing-8) * 2)`}
          >
            <DialogHeader
              title={triggerLabel}
              onOpenChange={(open) =>
                setModals((previous) => ({ ...previous, [id]: open }))
              }
            />
            <DialogBody>
              <VStack
                gap={0}
                style={{
                  position: "relative",
                  height: Math.max(
                    240,
                    layoutNumber(nodes.get(body)?.styles?.height),
                  ),
                  maxHeight: "60dvh",
                  width: "100%",
                  overflow: "auto",
                }}
              >
                {render(body, depth + 1, true)}
              </VStack>
            </DialogBody>
          </Dialog>
        </>
      );
    } else if (container)
      content = children.map((child) => render(child, depth + 1));
    else
      content = (
        <GeneratedControl
          node={node}
          label={label}
          disabled={disabled}
          theme={resolved}
          title={card.summary}
          change={(value) => session.current?.change(id, value)}
          action={() => session.current?.action(id)}
        >
          {node.component === "Button" &&
          children[0] &&
          nodes.get(children[0])?.component !== "Text" ? (
            <VStack
              gap={0}
              style={{
                position: "relative",
                width: layoutNumber(nodes.get(children[0])?.styles?.width),
                height: layoutNumber(nodes.get(children[0])?.styles?.height),
              }}
            >
              {render(children[0], depth + 1, true)}
            </VStack>
          ) : undefined}
        </GeneratedControl>
      );
    return (
      <VStack
        key={id}
        gap={0}
        className="generated-node"
        data-component-id={id}
        aria-label={
          typeof object(node.accessibility)?.label === "string"
            ? String(object(node.accessibility)?.label)
            : undefined
        }
        style={{
          ...paint,
          position: "absolute",
          left: resetPosition ? 0 : layoutNumber(styles.x),
          top: resetPosition ? 0 : layoutNumber(styles.y),
          width: Math.max(0, layoutNumber(styles.width)),
          height: Math.max(0, layoutNumber(styles.height)),
        }}
      >
        {content}
      </VStack>
    );
  }
  const root = nodes.get("root");
  return (
    <>
      <VStack
        className="generated-viewport"
        gap={0}
        style={{ maxBlockSize: widgetMaxHeight }}
        tabIndex={0}
        role="region"
        aria-label={card.summary}
        aria-busy={!root && !error}
      >
        <VStack
          ref={host}
          gap={0}
          className="generated-canvas"
          data-renderer="agenui-wasm"
          style={{
            height: root
              ? Math.max(
                  0,
                  layoutNumber(root.styles?.height) +
                    layoutNumber(root.styles?.y),
                )
              : undefined,
          }}
        >
          {root
            ? render("root")
            : !error && (
                <small role="status">{t("generatedUISurface.loadingInteractiveContent")}</small>
              )}
        </VStack>
      </VStack>
      {!!error && (
        <ErrorNotice
          error={error}
          retry={!root ? () => setAttempt((value) => value + 1) : undefined}
        />
      )}
    </>
  );
}
