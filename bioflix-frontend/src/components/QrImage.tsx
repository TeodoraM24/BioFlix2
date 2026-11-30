import { useEffect, useState } from 'react';
import { ticketApi } from '../api/endpoints';

/**
 * The QR endpoint (GET /api/v1/tickets/{id}/qr) is behind the gateway's "required" auth, so a plain
 * <img src> would get 401. Fetch it with the token and show it as a blob URL instead.
 */
export function QrImage({ qrUrl, alt, size = 180 }: { qrUrl: string; alt: string; size?: number }) {
  const [src, setSrc] = useState<string | null>(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    const controller = new AbortController();
    let objectUrl: string | null = null;
    setFailed(false);
    ticketApi
      .qr(qrUrl, controller.signal)
      .then((blob) => {
        objectUrl = URL.createObjectURL(blob);
        setSrc(objectUrl);
      })
      .catch(() => {
        if (!controller.signal.aborted) setFailed(true);
      });
    return () => {
      controller.abort();
      if (objectUrl) URL.revokeObjectURL(objectUrl);
    };
  }, [qrUrl]);

  if (failed) return <div className="qr qr-missing" style={{ width: size, height: size }}>QR unavailable</div>;
  if (!src) return <div className="qr qr-loading" style={{ width: size, height: size }} />;
  return <img className="qr" src={src} alt={alt} width={size} height={size} />;
}
