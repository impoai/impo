import assert from "node:assert/strict";
import test from "node:test";
import { JSDOM } from "jsdom";
import { act } from "react";
import { MemoryRouter, Route, useLocation, useNavigate } from "react-router";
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

for (const width of [390, 1280]) {
  test(`the entire Home gadget row activates and Back preserves Home at ${width}px`, async () => {
    Object.defineProperty(window, "innerWidth", {
      value: width,
      configurable: true,
    });
    const container = document.createElement("main");
    container.id = "astryx-app-shell-main";
    document.body.append(container);
    const root = createRoot(container);
    function Home() {
      return (
        <section data-testid="home">
          <FamilyGadgetRow
            gadget={{
              pairingId: "second-offline",
              name: "Kitchen speaker",
              online: false,
              location: { source: "ip", city: "San Francisco", region: "California", country: "US", latitude: 37.8, longitude: -122.4, at: "2026-11-24T00:00:00Z" },
            }}
          />
        </section>
      );
    }
    function Page() {
      const location = useLocation();
      const navigate = useNavigate();
      return (
        <section data-testid="detail">
          <output>{location.pathname}</output>
          <button onClick={() => navigate(gadgetBackTarget(location.state))}>
            Back
          </button>
        </section>
      );
    }
    // The tab host keeps the same Home subtree while its gadget page is open.
    const tabs = [{ path: "/location", element: <Home /> }];
    await act(async () => {
      root.render(
        <MemoryRouter initialEntries={["/location"]}>
          <RetainedTabRoutes tabs={tabs}>
            <Route path="/gadgets/:pairingId" element={<Page />} />
          </RetainedTabRoutes>
        </MemoryRouter>,
      );
    });
    const home = container.querySelector('[data-testid="home"]')!;
    try {
      for (const target of ["row", "label", "status", "icon", "Enter", " "]) {
        const row = home.querySelector<HTMLElement>(
          '[data-testid="family-location-gadget"]',
        )!;
        assert.equal(
          row.getAttribute("role"),
          "button",
          "the row itself owns activation",
        );
        assert.equal(row.tabIndex, 0);
        assert.match(row.textContent ?? "", /Near San Francisco, US/);
        assert.equal(
          row.querySelector("button"),
          null,
          "no separate inner button can swallow a row tap",
        );
        container.scrollTop = 120;
        container.dispatchEvent(new dom.window.Event("scroll"));
        await act(async () => {
          if (target === "Enter" || target === " ") {
            const event = new dom.window.KeyboardEvent("keydown", {
              key: target,
              bubbles: true,
              cancelable: true,
            });
            row.dispatchEvent(event);
            assert.equal(
              event.defaultPrevented,
              true,
              "Space must not scroll the Home sheet",
            );
          } else {
            const element =
              target === "icon"
                ? row.querySelector("svg")!
                : target === "label"
                  ? [...row.querySelectorAll("span")].find(
                      (x) => x.textContent === "Kitchen speaker",
                    )!
                  : target === "status"
                    ? [...row.querySelectorAll("span")].find(
                        (x) => x.textContent?.startsWith("Offline"),
                      )!
                    : row;
            element.dispatchEvent(
              new dom.window.MouseEvent("click", {
                bubbles: true,
                cancelable: true,
              }),
            );
          }
        });
        assert.equal(
          container.querySelector('[data-testid="detail"] output')?.textContent,
          "/gadgets/second-offline",
        );
        await act(async () => {
          container
            .querySelector<HTMLButtonElement>('[data-testid="detail"] button')!
            .click();
        });
        assert.equal(container.querySelector('[data-testid="detail"]'), null);
        assert.equal(
          container.querySelector('[data-testid="home"]'),
          home,
          "Back restores the same Home subtree",
        );
        assert.equal(
          container.scrollTop,
          120,
          "Back restores the Home viewport",
        );
      }
    } finally {
      await act(async () => root.unmount());
      container.remove();
    }
  });
}
