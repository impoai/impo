import { createContext, useContext, useMemo } from "react";
import { VStack } from "./ui";
import { widgetFromBlock } from "./api/generated-ui";
import GeneratedUISurface from "./GeneratedUISurface";

/** Whether a reply's widgets may submit, and where submissions go (contracts/reply-parts.md, Widgets). */
export interface WidgetHost {
  disabled: boolean;
  onAction: (text: string) => void;
}
export const WidgetContext = createContext<WidgetHost | undefined>(undefined);

/**
 * One `impo-widget` block of an answer, drawn in place: no title bar or card
 * frame; the summary is its accessibility label. A block this app cannot read
 * shows nothing. Each mounted widget has its own runtime session, so the same
 * widget in two messages keeps separate local state.
 */
export function Widget({ json, readOnly = false }: { json: string; readOnly?: boolean }) {
  const host = useContext(WidgetContext);
  const card = useMemo(() => widgetFromBlock(json), [json]);
  if (!card) return null;
  return (
    <VStack
      as="section"
      gap={0}
      className="widget"
      aria-label={card.summary}
      data-generated-ui={card.surfaceId}
    >
      <GeneratedUISurface
        key={card.document}
        card={card}
        disabled={readOnly || (host?.disabled ?? true)}
        onAction={host?.onAction ?? (() => {})}
      />
    </VStack>
  );
}
