import { t } from "./i18n/runtime";
import { featureNames } from "./feature-names";
import { useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useSession } from "./session";
import { erasePhotoLife, photoLifeView, shownPhotoLife } from "./photo-life";
import { Button, Confirm, Loading, Page, VStack } from "./ui";

/**
 * Photo Recap on a computer (contracts/photo-life.md), Personal only: the profile Impo wrote from the photos the person
 * indexed in Impo on iPhone, as statements with their evidence as text. This client has no photo index, so it offers
 * no search and opens no photo; it says when each iPhone last synced and can delete the profile. A Family's sidebar
 * lists the Family's Photos in this row's place.
 */
export default function MyPhotos() {
  const { api } = useSession();
  const cache = useQueryClient();
  const life = useQuery({ queryKey: ["/photo-life"], queryFn: ({ signal }) => photoLifeView(api, signal) });
  const [all, setAll] = useState(false);
  const shown = life.data ? shownPhotoLife(life.data) : undefined;
  const statement = (item: { text: string; evidence: string[] }, key: string | number) => (
    <VStack key={key} gap={1}>
      <p>{item.text}</p>
      {item.evidence.map((line) => (
        <small key={line} className="muted">
          {line}
        </small>
      ))}
    </VStack>
  );
  return (
    <Page
      topTitle={featureNames.photoRecap}
      eyebrow={featureNames.photoRecap}
      title={t("myPhotos.yourLifePhotos")}
      description={t("myPhotos.impoReadsYourPhotosImpo")}
    >
      <VStack gap={3} data-testid="photo-life">
        {life.isPending ? (
          <Loading label={t("myPhotos.loadingYourProfile")} />
        ) : !shown ? (
          <small>{t("myPhotos.couldnTLoadYourProfile")}</small>
        ) : shown.empty ? (
          <p className="muted" data-testid="photo-life.empty">
            {t("myPhotos.nothingHereYetImpoIphone")}
          </p>
        ) : (
          <VStack className="surface" gap={3} data-testid="photo-life.profile">
            <h3>{t("myPhotos.aboutYouFromYourPhotos")}</h3>
            {shown.state && <small data-testid="photo-life.state">{shown.state}</small>}
            {shown.summary && statement(shown.summary, "summary")}
            {all || (!shown.summary && shown.count <= 3)
              ? shown.sections.map((section) => (
                  <VStack key={section.key} gap={2}>
                    <small className="muted">{section.title}</small>
                    {section.statements.map(statement)}
                  </VStack>
                ))
              : shown.count > 0 && (
                  <small className="muted">
                    {shown.sections.map((section) => `${section.title} ${section.statements.length}`).join(" · ")}
                  </small>
                )}
            {(shown.count > 3 || (shown.summary && shown.count > 0)) && (
              <Button
                label={all ? t("myPhotos.showLess") : t("myPhotos.showAllStatements", { count: shown.count })}
                variant="ghost"
                onClick={() => setAll((open) => !open)}
              />
            )}
            {shown.sources.map((line) => (
              <small key={line} className="muted">
                {line}
              </small>
            ))}
            <small className="muted">
              {t("myPhotos.writtenByAiFromEvidence")}
            </small>
            <Confirm
              label={t("myPhotos.deleteProfile")}
              title={t("myPhotos.deleteProfileImpoWroteFrom")}
              description={t("myPhotos.profileTextYourIphonesSent")}
              action={async () => {
                cache.setQueryData(["/photo-life"], await erasePhotoLife(api, life.data!));
              }}
            />
          </VStack>
        )}
      </VStack>
    </Page>
  );
}
