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
const primaryButton = {
  ...roundButton,
  backgroundColor: "var(--color-accent)",
  color: "var(--color-on-accent)",
  borderWidth: "0",
  ":hover": { opacity: "0.9" },
};
// Rebyte-style unboxed editor inside one compact composer surface.
const fieldBox = {
  backgroundColor: "transparent",
  border: "0",
  borderRadius: "0",
  boxShadow: "none",
  outline: "none",
};

export const composerTheme = defineTheme({
  name: "impo-composer",
  extends: impoTheme,
  tokens: {
    "--radius-chat": "22px",
  },
  localTokens: {
    "--impo-composer-radius": "22px",
    "--impo-composer-text-size": "var(--impo-chat-text-size)",
    "--impo-composer-hold-size": "16px",
    "--impo-composer-leading": "24px",
    "--impo-composer-editor-height": "44px",
    "--impo-composer-button-size": "44px",
    "--impo-composer-mark-size": "34px",
    "--impo-composer-icon-size": "20px",
    "--impo-composer-border": "var(--impo-edge)",
    "--impo-composer-focus-border": "var(--color-accent)",
    "--impo-composer-shadow": "var(--shadow-med)",
    "--impo-composer-disabled-opacity": "0.45",
  },
  components: {
    stack: {
      base: {
        ":is(.message-composer)": {
          width: "100%",
          borderRadius: "var(--impo-composer-radius)",
          border: "var(--impo-line) solid var(--impo-composer-border)",
          backgroundColor: "var(--impo-glass)",
          backdropFilter: "var(--impo-glass-blur)",
          boxShadow: "var(--impo-composer-shadow)",
          transition: "border-color var(--duration-fast) var(--ease-standard)",
        },
        ":is(.message-composer):focus-within": {
          borderColor: "var(--impo-composer-focus-border)",
          outline: "var(--impo-line) solid var(--impo-composer-focus-border)",
        },
      },
    },
    "text-area": {
      base: {
        ...fieldBox,
        padding: "0",
        ":hover": fieldBox,
        ":focus-within": fieldBox,
      },
    },
    "text-area-control": {
      base: {
        minHeight: "var(--impo-composer-editor-height)",
        maxHeight: "calc(var(--impo-composer-leading) * 9)",
        width: "100%",
        paddingBlock: "calc((var(--impo-composer-editor-height) - var(--impo-composer-leading)) / 2)",
        paddingInline: "var(--spacing-1)",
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
      "variant:composer-recording": primaryButton,
      // docs/composer.md: voice mode's full-width Hold to talk bar.
      "variant:composer-hold": {
        height: "var(--impo-composer-editor-height)",
        width: "100%",
        backgroundColor: "transparent",
        color: "var(--color-text-primary)",
        borderWidth: "0",
        borderRadius: "var(--radius-full)",
        fontSize: "var(--impo-composer-hold-size)",
        fontWeight: "600",
        userSelect: "none",
        touchAction: "none",
        ":hover": { backgroundColor: "var(--color-overlay-hover)" },
      },
      "variant:composer-send": {
        ...primaryButton,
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
        value: { localTokens: { "--impo-composer-hold-size": "15px" } },
      },
      {
        when: { pointer: "coarse" },
        value: { localTokens: { "--impo-composer-hold-size": "16px" } },
      },
    ],
  },
});
