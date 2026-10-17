import {
  useLayoutEffect,
  useRef,
  type KeyboardEventHandler,
  type RefObject,
} from "react";
import {
  ChatComposer,
  useChatComposerContext,
  type ChatComposerProps,
} from "@astryxdesign/core/Chat";
import { TextArea } from "@astryxdesign/core/TextArea";
import { Theme } from "@astryxdesign/core/theme";
import { useAppearance } from "./appearance";
import { impoComposerTheme } from "./generated/impo-composer";
import "./generated/composer.css";

export function MessageComposer(props: ChatComposerProps) {
  const { appearance } = useAppearance();
  return (
    <Theme theme={impoComposerTheme} mode={appearance}>
      <ChatComposer {...props} density="balanced" elevation="low" />
    </Theme>
  );
}

export function MessageComposerInput({
  handleRef,
  isDisabled,
  onFiles,
  onKeyDown,
}: {
  handleRef: RefObject<HTMLTextAreaElement | null>;
  isDisabled: boolean;
  onFiles: (files: File[]) => void;
  onKeyDown: KeyboardEventHandler<HTMLTextAreaElement>;
}) {
  const context = useChatComposerContext();
  if (!context)
    throw new Error("MessageComposerInput requires MessageComposer");
  const inputControlRef = context.inputControlRef;
  const resize = useRef(() => {});
  useLayoutEffect(() => {
    const input = handleRef.current;
    if (!input) return;
    const control = { focus: () => input.focus() };
    if (inputControlRef) inputControlRef.current = control;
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
      if (inputControlRef?.current === control) inputControlRef.current = null;
    };
  }, [inputControlRef, handleRef]);
  useLayoutEffect(() => resize.current(), [context.value]);
  return (
    <TextArea
      ref={handleRef}
      label="Message"
      isLabelHidden
      rows={2}
      value={context.value}
      onChange={context.onChange}
      placeholder={context.placeholder}
      isDisabled={isDisabled}
      onKeyDown={onKeyDown}
      onPaste={(event) => {
        if (isDisabled || !event.clipboardData.files.length) return;
        event.preventDefault();
        onFiles(Array.from(event.clipboardData.files));
      }}
      onDragOver={(event) => {
        if (!isDisabled && event.dataTransfer.types.includes("Files"))
          event.preventDefault();
      }}
      onDrop={(event) => {
        if (isDisabled || !event.dataTransfer.files.length) return;
        event.preventDefault();
        onFiles(Array.from(event.dataTransfer.files));
      }}
    />
  );
}
