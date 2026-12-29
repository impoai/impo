import type { ImpoClient } from "./client";
import { Outbox, outgoingStorage } from "./outbox";
import { OutgoingCommands } from "./outgoing-commands";

type OwnerDelivery = { api: ImpoClient; conversations: Map<string, OutgoingCommands> };
type AccountDelivery = { owners: Map<string | undefined, OwnerDelivery>; close: () => void };
const accounts = new WeakMap<ImpoClient, AccountDelivery>();
const unavailable = new WeakMap<ImpoClient, (owner: string) => void>();

export function watchUnavailableChatOwner(account: ImpoClient, listener: (owner: string) => void) {
  unavailable.set(account, listener);
  return () => { if (unavailable.get(account) === listener) unavailable.delete(account); };
}

export function revokeChatOwner(account: ImpoClient, owner: string) {
  const delivery = accounts.get(account)?.owners;
  delivery?.get(owner)?.api.close();
  delivery?.delete(owner);
}

export function closeChatDelivery(account: ImpoClient) {
  accounts.get(account)?.close();
}

function ownerDelivery(account: ImpoClient, owner: string | undefined) {
  let session = accounts.get(account);
  if (!session) {
    account.controller.signal.throwIfAborted();
    const owners = new Map<string | undefined, OwnerDelivery>();
    const close = () => {
      account.controller.signal.removeEventListener("abort", close);
      accounts.delete(account);
      owners.forEach(({ api }) => api.close());
    };
    session = { owners, close };
    accounts.set(account, session);
    account.controller.signal.addEventListener("abort", close, { once: true });
  }
  const { owners } = session;
  let delivery = owners.get(owner);
  if (!delivery) {
    delivery = { api: account.forOwner(owner), conversations: new Map() };
    if (owner) delivery.api.onOwnerUnavailable = () => unavailable.get(account)?.(owner);
    owners.set(owner, delivery);
  }
  return delivery;
}

export function chatDeliveryClient(account: ImpoClient, owner: string | undefined) {
  return ownerDelivery(account, owner).api;
}

export function chatOutgoingCommands(account: ImpoClient, owner: string | undefined, conversation: string, storage = outgoingStorage()) {
  const { api, conversations } = ownerDelivery(account, owner);
  let commands = conversations.get(conversation);
  if (!commands) {
    commands = new OutgoingCommands(new Outbox(api.scope, conversation, storage), `${api.scope}:${conversation}`, storage, api.controller.signal);
    conversations.set(conversation, commands);
  }
  return commands;
}
