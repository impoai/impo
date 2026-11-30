import { Grid } from "@astryxdesign/core/Grid";
import { Link } from "@astryxdesign/core/Link";
import { ArrowUpRight } from "lucide-react";
import { Button, HStack, VStack } from "./ui";

/** A small introduction to the hardware catalog, shared by empty and setup views. */
export function GadgetDiscovery() {
  return (
    <VStack as="section" gap={5} aria-labelledby="gadget-discovery-title">
      <VStack gap={2}>
        <h3 id="gadget-discovery-title">Find your hardware.</h3>
        <p className="muted">
          Start with an ESP32 board, a Raspberry Pi or Linux device, or a
          ListenAI ARCS board. Explore displays, voice companions, buttons and
          sensors, then follow the setup guide for your device.
        </p>
      </VStack>
      <HStack gap={3} wrap="wrap">
        <Button
          label="Browse hardware"
          href="https://impo.ai/hardware/#hardware"
          target="_blank"
          rel="noopener noreferrer"
          variant="secondary"
          endContent={<ArrowUpRight />}
        />
        <Link
          href="https://impo.ai/hardware/#connect"
          isExternalLink
          isStandalone
        >
          Setup guides & SDK
        </Link>
      </HStack>
      <small>
        Check each device’s support status. Catalog entries marked “To review”
        have not been confirmed compatible with Impo.
      </small>
      <Grid columns={{ minWidth: 240, max: 2 }} gap={5}>
        <VStack as="figure" gap={3} className="gadget-project">
          <img
            src="https://impo.ai/assets/hardware/scene-05.webp"
            alt="Concept illustration of a voice companion on a desk"
            width="640"
            height="420"
            loading="lazy"
          />
          <VStack as="figcaption" gap={2}>
            <h4>An agent on your desk</h4>
            <p className="muted">
              Press a physical button, ask a question and hear your agent reply.
            </p>
          </VStack>
        </VStack>
        <VStack as="figure" gap={3} className="gadget-project">
          <img
            src="https://impo.ai/assets/hardware/scene-07.webp"
            alt="Concept illustration of a shared e-paper message display"
            width="640"
            height="420"
            loading="lazy"
          />
          <VStack as="figcaption" gap={2}>
            <h4>A note for everyone</h4>
            <p className="muted">
              Give shared messages a place on an e-paper display.
            </p>
          </VStack>
        </VStack>
      </Grid>
      <VStack gap={2}>
        <Link
          href="https://impo.ai/hardware/#ideas"
          isExternalLink
          isStandalone
        >
          Explore project ideas
        </Link>
        <small>
          These are concepts to prototype. Extra drivers, commands or
          integrations may be needed.
        </small>
      </VStack>
    </VStack>
  );
}
