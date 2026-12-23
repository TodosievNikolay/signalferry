/** A call did not succeed. The two subclasses need different reactions. */
export abstract class SignalFerryError extends Error {
}

/** SignalFerry understood the request and said no. The same request will fail again, so something has to be changed. */
export class RefusedError extends SignalFerryError {
  /** The HTTP status, for example 401 for a wrong API key or 404 for an unknown consumer. */
  readonly status: number;

  /** What is wrong with single fields of the request; empty if the problem is a different one. */
  readonly errors: Readonly<Record<string, string>>;

  constructor(message: string, status: number, errors: Record<string, string>) {
    super(message);
    this.status = status;
    this.errors = errors;
  }

  static {
    this.prototype.name = "RefusedError";
  }
}

/**
 * There was no usable answer, although the call was repeated where that is safe. The server may have done the work all
 * the same. A message can be sent again later: with the same key it is not delivered twice.
 */
export class UnavailableError extends SignalFerryError {
  static {
    this.prototype.name = "UnavailableError";
  }
}
