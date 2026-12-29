import { t } from "./i18n/runtime";
import {
  useLayoutEffect,
  useRef,
  type KeyboardEventHandler,
  type ReactNode,
  type RefObject,
} from "react";
import { HStack, VStack, StackItem } from "@astryxdesign/core/Layout";
import { TextArea } from "@astryxdesign/core/TextArea";
import { Theme } from "@astryxdesign/core/theme";
import { useAppearance } from "./appearance";
import { impoComposerTheme } from "./generated/impo-composer";
import "./generated/composer.css";
import { Button } from "./ui";
import { X } from "lucide-react";
import ReactMarkdown from "react-markdown";
import { quotePreview } from "./quoted-draft";

export function MessageComposer({
  className,
  handleRef,
  input,
  inputHint,
  headerActions,
  leadingActions,
  trailingActions,
  sendButton,
  quote,
}: {
  className: string;
  handleRef: RefObject<HTMLTextAreaElement | null>;
  input: ReactNode;
  inputHint?: ReactNode;
  headerActions?: ReactNode;
  leadingActions: ReactNode;
  trailingActions?: ReactNode;
  sendButton: ReactNode;
  quote?: { text: string; remove: () => void; disabled: boolean };
}) {
  const { appearance } = useAppearance();
  return (
    <Theme theme={impoComposerTheme} mode={appearance}>
      <VStack className="composer-above" gap={2}>{headerActions}</VStack>
      <VStack
        className={className}
        gap={2}
        padding={2}
        onClick={(event) => {
          if (
            event.target instanceof Element &&
            event.currentTarget.contains(event.target) &&
            !event.target.closest("button, a, input, textarea, [role='button'], [popover]")
          )
            handleRef.current?.focus();
        }}
      >
        {quote && (
          <HStack className="composer-quote" gap={2} vAlign="center">
            <StackItem size="fill" className="composer-quote-preview">
              <p>
                <ReactMarkdown allowedElements={["strong", "em", "del", "code"]} unwrapDisallowed>
                  {quotePreview(quote.text)}
                </ReactMarkdown>
              </p>
            </StackItem>
            <Button
              label={t("messageComposer.removeQuote")}
              isIconOnly
              icon={<X />}
              variant="toolbar"
              isDisabled={quote.disabled}
              onClick={quote.remove}
            />
          </HStack>
        )}
        <HStack gap={1} vAlign="end">
          {leadingActions}
          <StackItem size="fill" className="composer-input" style={{ minWidth: 0 }}>
            {input}
            {inputHint}
          </StackItem>
          {trailingActions}
          {sendButton}
        </HStack>
      </VStack>
    </Theme>
  );
}

export function MessageComposerInput({
  handleRef,
  value,
  onChange,
  placeholder,
  isDisabled,
  isReadOnly,
  onFiles,
  onKeyDown,
  onFocus,
  onBlur,
  onSelect,
  suggestions,
}: {
  handleRef: RefObject<HTMLTextAreaElement | null>;
  value: string;
  onChange: (value: string) => void;
  placeholder: string;
  isDisabled: boolean;
  isReadOnly: boolean;
  onFiles: (files: File[]) => void;
  onKeyDown: KeyboardEventHandler<HTMLTextAreaElement>;
  onFocus?: () => void;
  onBlur?: () => void;
  onSelect?: () => void;
  suggestions?: { listId: string; activeId: string };
}) {
  const resize = useRef(() => {});
  useLayoutEffect(() => {
    const input = handleRef.current;
    if (!input) return;
    resize.current = () => {
      const style = getComputedStyle(input);
      input.style.height = "0px";
      input.style.height = `${Math.min(parseFloat(style.maxHeight), Math.max(parseFloat(style.minHeight), input.scrollHeight))}px`;
    };
    let width = input.clientWidth;
    const observer = new ResizeObserver(() => {
      if (input.clientWidth !== width) {
        width = input.clientWidth;
        resize.current();
      }
    });
    observer.observe(input);
    return () => {
      observer.disconnect();
    };
  }, [handleRef]);
  useLayoutEffect(() => resize.current(), [value]);
  return (
    <TextArea
      ref={handleRef}
      label={t("messageComposer.message")}
      isLabelHidden
      rows={1}
      value={value}
      onChange={onChange}
      placeholder={placeholder}
      aria-keyshortcuts="/"
      aria-autocomplete={suggestions ? "list" : undefined}
      aria-controls={suggestions?.listId}
      aria-activedescendant={suggestions?.activeId}
      isDisabled={isDisabled}
      isReadOnly={isReadOnly}
      onKeyDown={onKeyDown}
      onFocus={onFocus}
      onBlur={onBlur}
      onSelect={onSelect}
      onPaste={(event) => {
        if (isDisabled || isReadOnly || !event.clipboardData.files.length) return;
        event.preventDefault();
        onFiles(Array.from(event.clipboardData.files));
      }}
      onDragOver={(event) => {
        if (!isDisabled && !isReadOnly && event.dataTransfer.types.includes("Files"))
          event.preventDefault();
      }}
      onDrop={(event) => {
        if (isDisabled || isReadOnly || !event.dataTransfer.files.length) return;
        event.preventDefault();
        onFiles(Array.from(event.dataTransfer.files));
      }}
    />
  );
}
