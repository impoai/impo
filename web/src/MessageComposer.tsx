import {
  useEffect,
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
  footerActions,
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
  footerActions?: ReactNode;
  sendButton: ReactNode;
  quote?: { text: string; remove: () => void; disabled: boolean };
}) {
  const { appearance } = useAppearance();
  return (
    <Theme theme={impoComposerTheme} mode={appearance}>
      <VStack
        className={className}
        gap={2}
        padding={2}
        onClick={(event) => {
          if (
            event.target instanceof Element &&
            !event.target.closest("button, a, input, textarea, [role='button']")
          )
            handleRef.current?.focus();
        }}
      >
        {headerActions}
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
              label="Remove quote"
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
        {footerActions}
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
}) {
  const resize = useRef(() => {});
  // Match Rebyte's global shortcut without consuming text or dialog input.
  useEffect(() => {
    const focusComposer = (event: KeyboardEvent) => {
      if (
        event.key !== "/" ||
        event.defaultPrevented ||
        event.isComposing ||
        event.keyCode === 229 ||
        event.metaKey ||
        event.ctrlKey ||
        event.altKey ||
        isDisabled ||
        isReadOnly
      )
        return;
      const target = event.composedPath()[0];
      if (
        target instanceof HTMLElement &&
        (target.isContentEditable ||
          target.closest('input, textarea, select, [role="textbox"]'))
      )
        return;
      const input = handleRef.current;
      if (!input || !input.checkVisibility() || input.closest("[inert]"))
        return;
      if (
        Array.from(
          document.querySelectorAll('[aria-modal="true"], dialog[open]'),
        ).some((dialog) => dialog.checkVisibility())
      )
        return;
      input.focus();
      if (document.activeElement === input) event.preventDefault();
    };
    window.addEventListener("keydown", focusComposer);
    return () => window.removeEventListener("keydown", focusComposer);
  }, [handleRef, isDisabled, isReadOnly]);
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
      label="Message"
      isLabelHidden
      rows={1}
      value={value}
      onChange={onChange}
      placeholder={placeholder}
      aria-keyshortcuts="/"
      isDisabled={isDisabled}
      isReadOnly={isReadOnly}
      onKeyDown={onKeyDown}
      onFocus={onFocus}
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
