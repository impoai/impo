import assert from "node:assert/strict";
import test from "node:test";
import { JSDOM } from "jsdom";
import { act } from "react";
import { MemoryRouter, Route, useLocation, useNavigate } from "react-router";
import { FamilyHomeSheet } from "../src/FamilyHomeSheet";
import { FamilyGadgetRow } from "../src/FamilyGadgetRow";
import { RetainedTabRoutes } from "../src/RetainedTabRoutes";
import { gadgetBackTarget } from "../src/gadget-navigation";

const dom = new JSDOM("<!doctype html><body></body>", {
  url: "https://example.test/app/",
});
Object.assign(globalThis, {
  window: dom.window,
  document: dom.window.document,
  HTMLElement: dom.window.HTMLElement,
  Element: dom.window.Element,
  IS_REACT_ACT_ENVIRONMENT: true,
});
const { createRoot } = await import("react-dom/client");

function pointer(
  target: Element,
  type: string,
  x: number,
  y: number,
  id = 1,
  primary = true,
) {
  const event = new dom.window.MouseEvent(type, {
    clientX: x,
    clientY: y,
    button: 0,
    bubbles: true,
    cancelable: true,
  });
  Object.defineProperties(event, {
    pointerId: { value: id },
    isPrimary: { value: primary },
  });
  target.dispatchEvent(event);
}

async function withHome(
  width: number,
  run: (
    home: HTMLElement,
    row: HTMLElement,
    host: HTMLElement,
  ) => Promise<void>,
) {
  Object.defineProperty(window, "innerWidth", {
    value: width,
    configurable: true,
  });
  const host = document.createElement("main");
  host.id = "astryx-app-shell-main";
  document.body.append(host);
  const root = createRoot(host);
  function Home() {
    return (
      <FamilyHomeSheet>
        <FamilyGadgetRow
          gadget={{ pairingId: "first", name: "Desk gadget", online: true }}
        />
        <FamilyGadgetRow
          gadget={{
            pairingId: "family-kitchen",
            name: "Kitchen speaker",
            online: false,
          }}
        />
      </FamilyHomeSheet>
    );
  }
  function Detail() {
    const location = useLocation(),
      navigate = useNavigate();
    return (
      <section data-testid="detail">
        <output>{location.pathname}</output>
        <button onClick={() => navigate(gadgetBackTarget(location.state))}>
          Home
        </button>
        <button onClick={() => navigate(-1)}>History Back</button>
      </section>
    );
  }
  await act(async () => {
    root.render(
      <MemoryRouter initialEntries={["/location"]}>
        <RetainedTabRoutes tabs={[{ path: "/location", element: <Home /> }]}>
          <Route path="/gadgets/:pairingId" element={<Detail />} />
        </RetainedTabRoutes>
      </MemoryRouter>,
    );
  });
  const home = host.querySelector<HTMLElement>(".family-location-list")!,
    row = home.querySelectorAll<HTMLElement>("[data-family-gadget]")[1];
  try {
    await run(home, row, host);
  } finally {
    await act(async () => root.unmount());
    host.remove();
  }
}

for (const width of [390, 1280]) {
  test(`Home sheet opens a pointer tap without a click event and retains Home on Back at ${width}px`, async () => {
    await withHome(width, async (home, row, host) => {
      home.scrollTop = 80;
      host.scrollTop = 120;
      host.dispatchEvent(new dom.window.Event("scroll"));
      await act(async () => {
        pointer(row.querySelector("svg")!, "pointerdown", 195, 730);
        // Parent scrolling/focus can retarget release to the sheet. No synthetic row click follows.
        pointer(home, "pointerup", 197, 733);
      });
      assert.equal(
        host.querySelector("output")?.textContent,
        "/gadgets/family-kitchen",
      );
      await act(async () => {
        host
          .querySelector<HTMLButtonElement>('[data-testid="detail"] button')!
          .click();
      });
      assert.equal(host.querySelector(".family-location-list"), home);
      assert.equal(home.scrollTop, 80);
      assert.equal(host.scrollTop, 120);
    });
  });
}

test("the click following pointer release creates only one history entry", async () => {
  await withHome(390, async (_home, row, host) => {
    await act(async () => {
      pointer(row, "pointerdown", 195, 730);
      pointer(row, "pointerup", 195, 730);
      row.dispatchEvent(
        new dom.window.MouseEvent("click", {
          bubbles: true,
          cancelable: true,
          detail: 1,
        }),
      );
    });
    await act(async () => {
      host
        .querySelectorAll<HTMLButtonElement>('[data-testid="detail"] button')[1]
        .click();
    });
    assert.equal(
      host.querySelector('[data-testid="detail"]'),
      null,
      "one history Back reaches Home",
    );
  });
});

for (const ending of [
  "drag",
  "return-after-drag",
  "pointercancel",
  "lostpointercapture",
  "second-pointer",
]) {
  test(`Home sheet does not open a gadget after ${ending}`, async () => {
    await withHome(390, async (home, row, host) => {
      await act(async () => {
        pointer(row, "pointerdown", 195, 730);
        if (ending === "drag" || ending === "return-after-drag")
          pointer(home, "pointermove", 195, 700);
        if (ending === "return-after-drag")
          pointer(home, "pointermove", 195, 730);
        if (ending === "pointercancel" || ending === "lostpointercapture")
          pointer(row, ending, 195, 730);
        if (ending === "second-pointer")
          pointer(row, "pointerdown", 200, 730, 2, false);
        pointer(home, "pointerup", 195, ending === "drag" ? 700 : 730);
        row.dispatchEvent(
          new dom.window.MouseEvent("click", {
            bubbles: true,
            cancelable: true,
            detail: 1,
          }),
        );
      });
      assert.equal(host.querySelector('[data-testid="detail"]'), null);
    });
  });
}

for (const [distance, opens] of [
  [8, true],
  [9, false],
] as const) {
  test(`Home sheet ${opens ? "accepts" : "rejects"} ${distance}px pointer movement`, async () => {
    await withHome(390, async (home, row, host) => {
      await act(async () => {
        pointer(row, "pointerdown", 195, 730);
        pointer(home, "pointermove", 195 + distance, 730);
        pointer(home, "pointerup", 195 + distance, 730);
      });
      assert.equal(!!host.querySelector('[data-testid="detail"]'), opens);
    });
  });
}

test("Home pointer tap still opens when a document listener consumes the subsequent click", async () => {
  await withHome(390, async (_home, row, host) => {
    const swallowClick = (event: Event) => {
      event.preventDefault();
      event.stopPropagation();
    };
    document.addEventListener("click", swallowClick, true);
    try {
      await act(async () => {
        pointer(row, "pointerdown", 195, 730);
        pointer(row, "pointerup", 195, 730);
        row.dispatchEvent(
          new dom.window.MouseEvent("click", {
            bubbles: true,
            cancelable: true,
            detail: 1,
          }),
        );
      });
      assert.equal(
        host.querySelector("output")?.textContent,
        "/gadgets/family-kitchen",
      );
    } finally {
      document.removeEventListener("click", swallowClick, true);
    }
  });
});
