import { ApiError } from '../api/client';

interface Props {
  error: unknown;
  onRetry?: () => void;
}

export function errorText(error: unknown): string {
  if (error instanceof ApiError) return error.detail || error.title;
  if (error instanceof Error) return error.message;
  return String(error);
}

/** Shows problem-details errors from the gateway/services, including field validation errors. */
export function ErrorMessage({ error, onRetry }: Props) {
  if (!error) return null;
  const fieldErrors = error instanceof ApiError ? error.fieldErrors : undefined;
  const status = error instanceof ApiError && error.status > 0 ? error.status : undefined;

  return (
    <div className="alert alert-error" role="alert">
      <div>
        {status ? <strong>{status} · </strong> : null}
        {errorText(error)}
      </div>
      {fieldErrors && (
        <ul className="field-errors">
          {Array.isArray(fieldErrors)
            ? fieldErrors.map((msg, i) => <li key={i}>{msg}</li>)
            : Object.entries(fieldErrors).map(([field, msg]) => (
                <li key={field}>
                  <code>{field}</code>: {msg}
                </li>
              ))}
        </ul>
      )}
      {onRetry && (
        <button type="button" className="btn btn-small" onClick={onRetry}>
          Try again
        </button>
      )}
    </div>
  );
}
