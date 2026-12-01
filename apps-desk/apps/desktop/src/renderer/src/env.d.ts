import type { DesktopBridge } from '../../shared/bridge';
import type { PopupBridge } from '../../shared/popup';

declare global {
  interface Window {
    // 상담 창 화면에만 있다.
    readonly desktop: DesktopBridge;
    // 울림 알림창 화면에만 있다.
    readonly popup: PopupBridge;
  }
}
