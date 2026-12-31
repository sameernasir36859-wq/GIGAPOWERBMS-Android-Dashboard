import React, { useEffect, useState } from 'react';
import { Download, Share, WifiOff, X } from 'lucide-react';

interface BeforeInstallPromptEvent extends Event {
  prompt: () => Promise<void>;
  userChoice: Promise<{ outcome: 'accepted' | 'dismissed' }>;
}

export function usePWAInstall() {
  const [deferredPrompt, setDeferredPrompt] = useState<BeforeInstallPromptEvent | null>(null);
  const [isInstalled, setIsInstalled] = useState(false);
  const [isIOS, setIsIOS] = useState(false);

  useEffect(() => {
    const standalone =
      window.matchMedia('(display-mode: standalone)').matches ||
      (window.navigator as unknown as { standalone?: boolean }).standalone === true;
    setIsInstalled(standalone);

    const ua = window.navigator.userAgent.toLowerCase();
    const ios = /iphone|ipad|ipod/.test(ua);
    const safari = /safari/.test(ua) && !/chrome|crios|fxios/.test(ua);
    setIsIOS(ios && safari);

    const handleBeforeInstall = (event: Event) => {
      event.preventDefault();
      setDeferredPrompt(event as BeforeInstallPromptEvent);
    };
    const handleInstalled = () => {
      setIsInstalled(true);
      setDeferredPrompt(null);
    };

    window.addEventListener('beforeinstallprompt', handleBeforeInstall);
    window.addEventListener('appinstalled', handleInstalled);
    return () => {
      window.removeEventListener('beforeinstallprompt', handleBeforeInstall);
      window.removeEventListener('appinstalled', handleInstalled);
    };
  }, []);

  const install = async (): Promise<boolean> => {
    if (!deferredPrompt) return false;
    await deferredPrompt.prompt();
    const choice = await deferredPrompt.userChoice;
    setDeferredPrompt(null);
    return choice.outcome === 'accepted';
  };

  return {
    canInstall: !isInstalled && (deferredPrompt !== null || isIOS),
    hasNativePrompt: deferredPrompt !== null,
    isIOS,
    isInstalled,
    install,
  };
}

export const PWAInstallButton: React.FC = () => {
  const { canInstall, hasNativePrompt, isIOS, install } = usePWAInstall();
  const [showIOSGuide, setShowIOSGuide] = useState(false);

  if (!canInstall) return null;

  return (
    <>
      <button
        type="button"
        onClick={() => {
          if (hasNativePrompt) {
            void install();
          } else if (isIOS) {
            setShowIOSGuide(true);
          }
        }}
        className="w-full inline-flex items-center justify-center gap-2 px-3 py-2 rounded-xl border gp-accent-soft hover:opacity-90 text-xs font-semibold transition-opacity whitespace-nowrap cursor-pointer"
      >
        <Download className="w-3.5 h-3.5 shrink-0" />
        <span>Install Desktop / App</span>
      </button>

      {showIOSGuide && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/60 backdrop-blur-xs p-4">
          <div className="w-full max-w-sm rounded-2xl border gp-border gp-surface p-5 space-y-3">
            <div className="flex items-center justify-between">
              <h3 className="font-display text-sm font-semibold">
                Add GIGAPOWERBMS to Home Screen
              </h3>
              <button
                type="button"
                aria-label="Close install instructions"
                onClick={() => setShowIOSGuide(false)}
                className="p-1 rounded-lg gp-inset gp-muted hover:opacity-90 cursor-pointer"
              >
                <X className="w-4 h-4" />
              </button>
            </div>
            <p className="text-xs gp-muted leading-relaxed">
              In Safari, tap the <Share className="inline w-3.5 h-3.5 mx-0.5 gp-accent-text" /> Share button and choose{' '}
              <strong className="text-[var(--gp-text)]">Add to Home Screen</strong> to launch GIGAPOWERBMS like a native app.
            </p>
            <button
              type="button"
              onClick={() => setShowIOSGuide(false)}
              className="w-full py-2 rounded-xl gp-accent-btn text-xs font-semibold cursor-pointer"
            >
              Got it
            </button>
          </div>
        </div>
      )}
    </>
  );
};

export const OfflineIndicator: React.FC = () => {
  const [online, setOnline] = useState(
    typeof navigator === 'undefined' ? true : navigator.onLine
  );

  useEffect(() => {
    const onOnline = () => setOnline(true);
    const onOffline = () => setOnline(false);
    window.addEventListener('online', onOnline);
    window.addEventListener('offline', onOffline);
    return () => {
      window.removeEventListener('online', onOnline);
      window.removeEventListener('offline', onOffline);
    };
  }, []);

  if (online) return null;

  return (
    <div
      role="status"
      aria-live="polite"
      className="flex items-center justify-center gap-2 bg-amber-500/15 border-b border-amber-500/35 px-4 py-1.5 text-xs font-medium text-amber-800 dark:text-amber-200"
    >
      <WifiOff className="w-3.5 h-3.5 shrink-0" />
      <span>Browser is offline — live Firebase BMS updates will resume when reconnected.</span>
    </div>
  );
};
