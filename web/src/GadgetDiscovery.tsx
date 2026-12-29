import { t } from "./i18n/runtime";
import { Grid } from "@astryxdesign/core/Grid";
import { Link } from "@astryxdesign/core/Link";
import { ArrowUpRight } from "lucide-react";
import { Button, HStack, VStack } from "./ui";

/** A small introduction to the hardware catalog, shared by empty and setup views. */
export function GadgetDiscovery() {
  return (
    <VStack as="section" gap={5} aria-labelledby="gadget-discovery-title">
      <VStack gap={2}>
        <h3 id="gadget-discovery-title">{t("gadgetDiscovery.findYourHardware")}</h3>
        <p className="muted">
          {t("gadgetDiscovery.startWithEsp32BoardRaspberry")}
        </p>
      </VStack>
      <HStack gap={3} wrap="wrap">
        <Button
          label={t("gadgetDiscovery.browseHardware")}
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
          {t("gadgetDiscovery.setupGuidesSdk")}
        </Link>
      </HStack>
      <small>
        {t("gadgetDiscovery.checkEachDeviceSSupport")}
      </small>
      <Grid columns={{ minWidth: 240, max: 2 }} gap={5}>
        <VStack as="figure" gap={3} className="gadget-project">
          <img
            src="https://impo.ai/assets/hardware/scene-05.webp"
            alt={t("gadgetDiscovery.conceptIllustrationVoiceCompanionDesk")}
            width="640"
            height="420"
            loading="lazy"
          />
          <VStack as="figcaption" gap={2}>
            <h4>{t("gadgetDiscovery.agentYourDesk")}</h4>
            <p className="muted">
              {t("gadgetDiscovery.pressPhysicalButtonAskQuestion")}
            </p>
          </VStack>
        </VStack>
        <VStack as="figure" gap={3} className="gadget-project">
          <img
            src="https://impo.ai/assets/hardware/scene-07.webp"
            alt={t("gadgetDiscovery.conceptIllustrationSharedEPaper")}
            width="640"
            height="420"
            loading="lazy"
          />
          <VStack as="figcaption" gap={2}>
            <h4>{t("gadgetDiscovery.noteEveryone")}</h4>
            <p className="muted">
              {t("gadgetDiscovery.giveSharedMessagesPlaceE")}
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
          {t("gadgetDiscovery.exploreProjectIdeas")}
        </Link>
        <small>
          {t("gadgetDiscovery.theseAreConceptsPrototypeExtra")}
        </small>
      </VStack>
    </VStack>
  );
}
