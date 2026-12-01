import { useEffect } from 'react';

// 창 단추는 Windows 가 그려서 화면의 CSS 가 닿지 않는다. 밝은 테마 하나뿐이라 한 번만 알린다.
export function useWindowTheme(): void {
  useEffect(() => {
    window.desktop.setWindowTheme('light');
  }, []);
}
