type Flight<T> = { controller: AbortController; result: Promise<T>; waiting: number };

export class SharedWork<T> {
  private flights = new Map<string, Flight<T>>();

  run(key: string, signal: AbortSignal | undefined, work: (signal: AbortSignal) => Promise<T>): Promise<T> {
    if (signal?.aborted) return Promise.reject(signal.reason);
    const flight = this.flights.get(key) ?? this.start(key, work);
    flight.waiting++;
    return new Promise<T>((resolve, reject) => {
      let waiting = true;
      const leave = () => {
        if (!waiting) return;
        waiting = false;
        signal?.removeEventListener("abort", abort);
        if (--flight.waiting || this.flights.get(key) !== flight) return;
        this.flights.delete(key);
        flight.controller.abort();
      };
      const abort = () => { leave(); reject(signal!.reason); };
      signal?.addEventListener("abort", abort, { once: true });
      flight.result.then((value) => { leave(); resolve(value); }, (error) => { leave(); reject(error); });
    });
  }

  private start(key: string, work: (signal: AbortSignal) => Promise<T>): Flight<T> {
    const controller = new AbortController();
    const flight = { controller, result: work(controller.signal), waiting: 0 };
    this.flights.set(key, flight);
    const done = () => { if (this.flights.get(key) === flight) this.flights.delete(key); };
    flight.result.then(done, done);
    return flight;
  }
}

export function limiter(simultaneous: number) {
  let running = 0;
  const queue: (() => void)[] = [];
  return async <T>(signal: AbortSignal, work: () => Promise<T>): Promise<T> => {
    while (running >= simultaneous) await new Promise<void>((resolve) => queue.push(resolve));
    running++;
    try {
      signal.throwIfAborted();
      return await work();
    } finally {
      running--;
      queue.shift()?.();
    }
  };
}
