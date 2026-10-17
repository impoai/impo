import { defineTheme } from "@astryxdesign/core/theme";
import { impoTheme } from "./theme";

const roundButton = {
  width: "var(--impo-composer-button-size)",
  height: "var(--impo-composer-button-size)",
  minWidth: "var(--impo-composer-button-size)",
  padding: "0",
  borderRadius: "var(--radius-full)",
  flexShrink: "0",
};
// The study's desktop composer: a bordered field box above the action row.
const fieldBox = {
  backgroundColor: "var(--impo-composer-field-fill)",
  border: "var(--impo-line) solid var(--impo-composer-field-border)",
  borderRadius: "var(--impo-composer-field-radius)",
  boxShadow: "none",
  outline: "none",
};

export const composerTheme = defineTheme({
  name: "impo-composer",
  extends: impoTheme,
  tokens: {
    "--radius-chat": "24px",
  },
  localTokens: {
    "--impo-composer-radius": "24px",
    "--impo-composer-padding": "9px",
    "--impo-composer-gap": "8px",
    "--impo-composer-text-size": "16px",
    "--impo-composer-leading": "24px",
    "--impo-composer-editor-height": "42px",
    "--impo-composer-field-radius": "12px",
    "--impo-composer-field-fill": "var(--color-background-surface)",
    "--impo-composer-field-border": "var(--color-border-emphasized)",
    "--impo-composer-button-size": "44px",
    "--impo-composer-icon-size": "20px",
    "--impo-composer-border": "var(--color-border-emphasized)",
    "--impo-composer-focus-border": "var(--color-accent)",
    "--impo-composer-shadow": "var(--shadow-low)",
    "--impo-composer-disabled-opacity": "0.45",
    "--impo-recording-blue": ["#0568cf", "#123f78"],
    "--impo-recording-glow": ["#68c9ff80", "#246da880"],
    "--impo-recording-ink": "#ffffff",
    "--impo-recording-control-fill": "#ffffff1f",
    "--impo-recording-control-hover": "#ffffff33",
  },
  components: {
    "chat-composer": {
      base: {
        width: "100%",
        "--_chat-composer-padding": "var(--impo-composer-padding)",
        gap: "var(--impo-composer-gap)",
        borderRadius: "var(--impo-composer-radius)",
        border: "var(--impo-line) solid var(--impo-composer-border)",
        backgroundColor: "var(--color-background-surface)",
        boxShadow: "var(--impo-composer-shadow)",
        transition: "border-color var(--duration-fast) var(--ease-standard)",
        ":focus-within": {
          borderColor: "var(--impo-composer-focus-border)",
        },
        ":is(.is-recording)": {
          "--color-background-popover": "transparent",
          "--impo-composer-field-fill": "transparent",
          "--impo-composer-field-border": "var(--impo-recording-control-hover)",
          backgroundImage:
            "linear-gradient(to top, var(--impo-recording-blue) 0%, var(--impo-recording-blue) 40%, var(--impo-recording-glow) 70%, transparent 100%)",
          borderColor: "var(--impo-recording-blue)",
        },
      },
    },
    "text-area": {
      base: {
        ...fieldBox,
        padding: "0",
        ":hover": fieldBox,
        ":focus-within": {
          ...fieldBox,
          borderColor: "var(--impo-composer-focus-border)",
        },
      },
    },
    "text-area-control": {
      base: {
        minHeight: "var(--impo-composer-editor-height)",
        maxHeight: "calc(var(--impo-composer-leading) * 9)",
        width: "100%",
        paddingBlock: "9px",
        paddingInline: "12px",
        fontSize: "var(--impo-composer-text-size)",
        lineHeight: "var(--impo-composer-leading)",
        resize: "none",
        caretColor: "var(--color-text-primary)",
        "::placeholder": { color: "var(--impo-text-tertiary)" },
      },
    },
    button: {
      "variant:composer-attach": {
        ...roundButton,
        backgroundColor: "transparent",
        color: "var(--color-icon-primary)",
        borderWidth: "0",
        ":hover": { backgroundColor: "var(--color-overlay-hover)" },
      },
      "variant:composer-voice": {
        ...roundButton,
        backgroundColor: "transparent",
        color: "var(--color-icon-primary)",
        borderWidth: "0",
        ":hover": { backgroundColor: "var(--color-overlay-hover)" },
      },
      "variant:composer-recording": {
        ...roundButton,
        backgroundColor: "var(--impo-recording-control-fill)",
        color: "var(--impo-recording-ink)",
        borderWidth: "0",
        ":hover": { backgroundColor: "var(--impo-recording-control-hover)" },
      },
      "variant:composer-send": {
        ...roundButton,
        backgroundColor: "var(--color-accent)",
        color: "var(--color-on-accent)",
        borderWidth: "0",
        ":hover": { opacity: "0.9" },
        ':is(:disabled,[aria-disabled="true"])': {
          backgroundColor: "var(--color-accent)",
          color: "var(--color-on-accent)",
          opacity: "var(--impo-composer-disabled-opacity)",
        },
      },
    },
  },
  adaptations: {
    rules: [
      {
        when: { width: { below: "sm" } },
        value: { localTokens: { "--impo-composer-text-size": "15px" } },
      },
      {
        when: { pointer: "coarse" },
        value: { localTokens: { "--impo-composer-text-size": "16px" } },
      },
    ],
  },
});
