import { t } from "./i18n/runtime";
import { useEffect, useMemo, useRef, useState, type KeyboardEvent as ReactKeyboardEvent } from "react";
import { Search, User } from "lucide-react";
import {
  FamilyMark,
  SpacePicture,
  useSpaceChoices,
  useSwitchSpace,
  type SpaceChoice,
} from "./FamilyContext";
import { SpaceRowLines, spaceRowLabel } from "./SpaceRowLines";
import { BoostedPicture } from "./BoostBadge";

export function CommandPalette() {
  const dialog = useRef<HTMLDialogElement>(null);
  const [open, setOpen] = useState(false);
  useEffect(() => {
    const shortcut = (event: KeyboardEvent) => {
      if (event.key.toLowerCase() !== "k" || !(event.metaKey || event.ctrlKey) || event.shiftKey || event.altKey ||
          event.isComposing) return;
      const covered = Array.from(document.querySelectorAll('[aria-modal="true"], dialog[open]'))
        .some((element) => element !== dialog.current && element.checkVisibility());
      if (!open && covered) return;
      event.preventDefault();
      setOpen((value) => !value);
    };
    window.addEventListener("keydown", shortcut);
    return () => window.removeEventListener("keydown", shortcut);
  }, [open]);
  useEffect(() => {
    const element = dialog.current;
    if (!element) return;
    if (open && !element.open) {
      element.showModal();
      element.querySelector("input")?.focus();
    }
    if (!open && element.open) element.close();
  }, [open]);
  return (
    <dialog
      ref={dialog}
      className="command-palette"
      aria-label={t("commandPalette.commandMenu")}
      onClose={() => setOpen(false)}
      onMouseDown={(event) => {
        const box = event.currentTarget.getBoundingClientRect();
        const outside = event.clientX < box.left || event.clientX > box.right ||
          event.clientY < box.top || event.clientY > box.bottom;
        if (event.target === event.currentTarget && outside) setOpen(false);
      }}
    >
      {open && <CommandList close={() => setOpen(false)} />}
    </dialog>
  );
}

function CommandList({ close }: { close: () => void }) {
  const choices = useSpaceChoices();
  const switchSpace = useSwitchSpace();
  const [query, setQuery] = useState("");
  const [moved, setMoved] = useState<number>();
  const shown = useMemo(() => {
    const words = query.trim().toLowerCase();
    return words ? choices.filter((choice) => choice.title.toLowerCase().includes(words)) : choices;
  }, [choices, query]);
  const first = query.trim() ? 0 : Math.max(0, shown.findIndex((choice) => choice.open));
  const active = Math.min(moved ?? first, Math.max(shown.length - 1, 0));
  useEffect(() => {
    document.getElementById(`command-option-${active}`)?.scrollIntoView({ block: "nearest" });
  }, [active]);
  const choose = (choice: SpaceChoice | undefined) => {
    if (!choice) return;
    close();
    if (!choice.open) switchSpace(choice.owner);
  };
  const key = (event: ReactKeyboardEvent<HTMLInputElement>) => {
    if (event.nativeEvent.isComposing || event.nativeEvent.keyCode === 229) return;
    if ((event.key === "ArrowDown" || event.key === "ArrowUp") && shown.length) {
      event.preventDefault();
      setMoved((active + (event.key === "ArrowDown" ? 1 : -1) + shown.length) % shown.length);
    } else if (event.key === "Enter") {
      event.preventDefault();
      choose(shown[active]);
    }
  };
  return (
    <>
      <div className="command-search">
        <Search className="command-search-icon" strokeWidth={1.75} aria-hidden="true" />
        <input
          className="command-input"
          role="combobox"
          aria-label={t("commandPalette.searchSpaces")}
          aria-expanded="true"
          aria-controls="command-list"
          aria-autocomplete="list"
          aria-activedescendant={shown.length ? `command-option-${active}` : undefined}
          placeholder={t("commandPalette.switchSpace")}
          autoComplete="off"
          spellCheck={false}
          value={query}
          onChange={(event) => {
            setQuery(event.target.value);
            setMoved(undefined);
          }}
          onKeyDown={key}
        />
      </div>
      <div className="command-body">
        {shown.length ? (
          <>
            <p className="command-group" id="command-group-spaces">{t("app.spaces")}</p>
            <ul className="command-list" id="command-list" role="listbox" aria-labelledby="command-group-spaces">
              {shown.map((choice, index) => (
                <li
                  key={choice.owner ?? "personal"}
                  id={`command-option-${index}`}
                  className="command-option"
                  role="option"
                  aria-selected={index === active}
                  aria-label={spaceRowLabel(choice)}
                  aria-current={choice.open || undefined}
                  data-active={index === active || undefined}
                  onMouseMove={() => index !== active && setMoved(index)}
                  onMouseDown={(event) => event.preventDefault()}
                  onClick={() => choose(choice)}
                >
                  <ChoicePicture choice={choice} />
                  <SpaceRowLines choice={choice} />
                </li>
              ))}
            </ul>
          </>
        ) : (
          <p className="command-empty">{t("commandPalette.noMatchingSpaces")}</p>
        )}
      </div>
      <div className="command-footer" aria-hidden="true">
        <span><kbd>↑</kbd><kbd>↓</kbd>{t("commandPalette.move")}</span>
        <span><kbd>↵</kbd>{t("commandPalette.switch")}</span>
        <span><kbd>{t("commandPalette.esc")}</kbd>{t("echoNotes.close")}</span>
      </div>
    </>
  );
}

function ChoicePicture({ choice }: { choice: SpaceChoice }) {
  const { look } = choice;
  const drawn = look.kind === "personal" ? look.known : look.people.length > 0;
  const boosted = look.kind === "family" ? choice.boosted : undefined;
  return (
    <span className="command-picture" aria-hidden="true">
      {drawn ? (
        <SpacePicture look={look} boosted={boosted} />
      ) : (
        <BoostedPicture boosted={boosted} size={28} shape="circle">
          <span className={look.kind === "family" ? "command-picture-mark" : "command-picture-mark personal-mark"}>
            {look.kind === "family" ? <FamilyMark size={15} /> : <User width={15} height={15} strokeWidth={1.75} />}
          </span>
        </BoostedPicture>
      )}
    </span>
  );
}
