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
      title="Your life in photos"
      description="Impo reads your photos in the Impo app on iPhone, where they stay, and writes what they show about your life. Only you see your photos. This computer has no photo index: connecting photos, searching them and asking with photos are in Impo on iPhone."
    >
      <VStack gap={3} data-testid="photo-life">
        {life.isPending ? (
          <Loading label="Loading your profile…" />
        ) : !shown ? (
          <small>Couldn't load your profile. Check your connection.</small>
        ) : shown.empty ? (
          <p className="muted" data-testid="photo-life.empty">
            Nothing here yet. In Impo on iPhone, open Photos and tap Continue.
          </p>
        ) : (
          <VStack className="surface" gap={3} data-testid="photo-life.profile">
            <h3>About you, from your photos</h3>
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
                label={all ? "Show less" : `Show all ${shown.count} ${shown.count === 1 ? "statement" : "statements"}`}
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
              Written by AI from evidence. The photos behind each statement open in Impo on the iPhone that holds them;
              what changed on an iPhone since it last synced is not here yet.
            </small>
            <Confirm
              label="Delete profile"
              title="Delete the profile Impo wrote from your photos?"
              description="The profile and the text your iPhones sent are erased from Impo. Photos and indexes stay on the iPhones."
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
