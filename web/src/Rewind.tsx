import { useSearchParams } from "react-router";
import { HStack, RewindMark, TopBar, VStack } from "./ui";
import { EchoNoteList, EchoNoteReader } from "./EchoNotes";
import { DesktopRewindControl } from "./DesktopRewind";
import { BrowserRewindNotice } from "./BrowserRewindNotice";

/**
 * The Rewind page, laid out like the iOS Rewind tab: the Rewind mark beside its one-line lede
 * (the top bar already names the page), the controls, then every session grouped by day with its
 * summary or status. `?note=<id>` opens one Rewind.
 */
export default function Rewind() {
  const [params, setParams] = useSearchParams();
  const note = params.get("note");
  if (note)
    return <EchoNoteReader key={note} id={note} back={() => setParams({})} />;
  return (
    <>
      <TopBar title="Rewind" />
      <VStack className="page" gap={6}>
        <HStack gap={3} vAlign="center">
          <RewindMark size={42} />
          <p className="lede">
            {window.impoDesktop
              ? "Start a Rewind now. Return to the details later."
              : "Your Rewinds, notes and transcripts in one place."}
          </p>
        </HStack>
        <BrowserRewindNotice />
        <DesktopRewindControl openSession={(note) => setParams({ note })} />
        <EchoNoteList open={(note) => setParams({ note })} />
      </VStack>
    </>
  );
}
