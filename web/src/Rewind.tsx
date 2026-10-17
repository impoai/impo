import { useSearchParams } from "react-router";
import { PageHeading, RewindMark, TopBar, VStack } from "./ui";
import { EchoNoteList, EchoNoteReader } from "./EchoNotes";
import { DesktopRewindControl } from "./DesktopRewind";

/**
 * The Rewind page, laid out like the iOS Rewind tab: the Rewind mark and controls, then every
 * session grouped by day with its summary or status. `?note=<id>` opens one Rewind.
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
        <VStack gap={4}>
          <RewindMark size={42} />
          <PageHeading
            title="Rewind"
            description="Start a Rewind now. Return to the details later."
          />
        </VStack>
        <DesktopRewindControl openSession={(note) => setParams({ note })} />
        <EchoNoteList open={(note) => setParams({ note })} />
      </VStack>
    </>
  );
}
