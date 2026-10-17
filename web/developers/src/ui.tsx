// Copyright (c) Meta Platforms, Inc. and affiliates.
// Frame adapted from the Astryx technical documentation template.
import { useEffect, useRef, useState, type ReactNode } from "react";
import { Layout, LayoutContent, LayoutPanel } from "@astryxdesign/core/Layout";
import { VStack, HStack } from "@astryxdesign/core/Stack";
import { Text, Heading } from "@astryxdesign/core/Text";
import { Button } from "@astryxdesign/core/Button";
import { Outline } from "@astryxdesign/core/Outline";
import { useMediaQuery } from "@astryxdesign/core/hooks";
import { Token } from "@astryxdesign/core/Token";
import { ListItem } from "@astryxdesign/core/List";
import { Card } from "@astryxdesign/core/Card";
import type { ComponentProps } from "react";
import { APIError, type Connection, type RequestAPI } from "./api";

export function Page({
  eyebrow,
  title,
  description,
  children,
  outline,
  back,
  wide = false,
}: {
  /** A link to the parent list, above the title. */
  back?: { label: string; href: string };
  /** Small uppercase label above the title. */
  eyebrow?: string;
  title: string;
  description?: string;
  children: ReactNode;
  outline?: { id: string; label: string; level: number }[];
  /** Tables of units need more room than reading pages. */
  wide?: boolean;
}) {
  const mobile = useMediaQuery("(max-width: 768px)");
  return (
    <Layout
      height="auto"
      contentWidth={wide ? 1200 : 960}
      end={
        !mobile && outline ? (
          <LayoutPanel
            isScrollable={false}
            label="On this page"
            role="complementary"
            style={{
              position: "sticky",
              top: "var(--spacing-8)",
              alignSelf: "start",
            }}
          >
            <Outline items={outline} />
          </LayoutPanel>
        ) : undefined
      }
      content={
        <LayoutContent isScrollable={false} padding={8}>
          <VStack gap={8}>
            <VStack gap={3}>
              {back && <BackLink label={back.label} href={back.href} />}
              {eyebrow && (
                <Text
                  type="supporting"
                  color="secondary"
                  weight="semibold"
                  style={{
                    letterSpacing: "0.12em",
                    textTransform: "uppercase",
                  }}
                >
                  {eyebrow}
                </Text>
              )}
              <Heading level={1}>{title}</Heading>
              {description && (
                <Text type="body" color="secondary">
                  {description}
                </Text>
              )}
            </VStack>
            {children}
          </VStack>
        </LayoutContent>
      }
    />
  );
}
export function ErrorMessage({ error }: { error: string | null }) {
  return error ? (
    <Text role="alert" weight="semibold">
      {error}
    </Text>
  ) : null;
}

export function DetailRow({
  description,
  endContent,
  ...props
}: ComponentProps<typeof ListItem>) {
  const mobile = useMediaQuery("(max-width: 768px)");
  return (
    <ListItem
      {...props}
      description={
        mobile && endContent ? (
          <VStack gap={3}>
            {description && (
              <Text type="supporting" color="secondary">
                {description}
              </Text>
            )}
            {endContent}
          </VStack>
        ) : (
          description
        )
      }
      endContent={mobile ? undefined : endContent}
    />
  );
}
export function useResource<T>(api: RequestAPI, path: string) {
  const [state, setState] = useState<{
    path: string;
    data?: T;
    error: string | null;
    errorCode?: string;
    loading: boolean;
  }>({ path, error: null, loading: true });
  const [revision, setRevision] = useState(0);
  useEffect(() => {
    const abort = new AbortController();
    setState((old) => ({
      path,
      data: old.path === path ? old.data : undefined,
      error: null,
      loading: true,
    }));
    api<T>(path, "GET", undefined, abort.signal)
      .then((data) => {
        if (!abort.signal.aborted)
          setState({ path, data, error: null, loading: false });
      })
      .catch((error) => {
        if (!abort.signal.aborted)
          setState((old) => ({
            path,
            data: old.path === path ? old.data : undefined,
            error: error.message,
            errorCode: error instanceof APIError ? error.code : undefined,
            loading: false,
          }));
      });
    return () => abort.abort();
  }, [api, path, revision]);
  return {
    ...state,
    data: state.path === path ? state.data : undefined,
    reload: () => setRevision((value) => value + 1),
  };
}
export function useAction() {
  const alive = useRef(true);
  const running = useRef(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    alive.current = true;
    return () => {
      alive.current = false;
    };
  }, []);
  async function run<T>(action: () => Promise<T>, done?: (value: T) => void) {
    if (running.current) return;
    running.current = true;
    setBusy(true);
    setError(null);
    try {
      const result = await action();
      if (alive.current) done?.(result);
    } catch (error) {
      if (alive.current)
        setError(error instanceof Error ? error.message : "Please try again.");
    } finally {
      running.current = false;
      if (alive.current) setBusy(false);
    }
  }
  return { busy, error, run };
}
export function ResourceState({
  loading,
  error,
  reload,
}: {
  loading: boolean;
  error: string | null;
  reload: () => void;
}) {
  return (
    <VStack gap={3}>
      {loading && <Text role="status">Loading…</Text>}
      <ErrorMessage error={error} />
      {error && (
        <HStack>
          <Button label="Try again" onClick={reload} />
        </HStack>
      )}
    </VStack>
  );
}
export function ConfirmButton({
  label,
  title,
  description,
  note,
  action,
  done,
  variant = "destructive",
}: {
  label: string;
  /** Question shown above the description while confirming, e.g. "Revoke Production server?". */
  title?: string;
  description: string;
  /** Muted text beside the button before it is pressed. */
  note?: string;
  action: () => Promise<unknown>;
  done: () => void;
  variant?: "destructive" | "primary";
}) {
  const [confirm, setConfirm] = useState(false);
  const operation = useAction();
  return (
    <VStack gap={2}>
      {confirm ? (
        <Card variant="muted" padding={4}>
          <VStack gap={3}>
            {title && <Text weight="semibold">{title}</Text>}
            <Text type="supporting">{description}</Text>
            <HStack gap={2}>
              <Button
                label={`Confirm ${label.toLowerCase()}`}
                variant={variant}
                isLoading={operation.busy}
                onClick={() =>
                  void operation.run(action, () => {
                    setConfirm(false);
                    done();
                  })
                }
              />
              <Button
                label="Cancel"
                variant="ghost"
                isDisabled={operation.busy}
                onClick={() => setConfirm(false)}
              />
            </HStack>
          </VStack>
        </Card>
      ) : (
        // A primary action keeps its weight before confirmation; a destructive one stays quiet.
        <HStack gap={3} vAlign="center" style={{ flexWrap: "wrap" }}>
          <Button
            label={label}
            variant={variant === "primary" ? "primary" : "ghost"}
            size={variant === "primary" ? undefined : "sm"}
            onClick={() => setConfirm(true)}
          />
          {note && (
            <Text type="supporting" color="secondary">
              {note}
            </Text>
          )}
        </HStack>
      )}
      <ErrorMessage error={operation.error} />
    </VStack>
  );
}
export function ConnectionStatus({ connection }: { connection: Connection }) {
  const label =
    connection.decision === "approved"
      ? connection.credentialsIssuedAt
        ? "Paired"
        : "Authorized"
      : connection.decision === "pending" &&
          Date.parse(connection.expiresAt) < Date.now()
        ? "Expired"
        : connection.decision;
  return (
    <Token
      label={label[0].toUpperCase() + label.slice(1)}
      color={label === "Paired" ? "green" : "gray"}
    />
  );
}
export const dateLabel = (date: string | null) =>
  date ? new Date(date).toLocaleString() : "Never";

/** A link back to the parent list, aligned with the page content. */
export function BackLink({ label, href }: { label: string; href: string }) {
  return (
    <HStack>
      <Button label={`← ${label}`} variant="ghost" size="sm" href={href} />
    </HStack>
  );
}
