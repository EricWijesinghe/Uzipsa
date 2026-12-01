// Stand-in for src/sections/admin in the staff native build (metro.config.js): no admin screens.

import type { ComponentType } from 'react';

export const ADMIN_MARK = '';
export const ADMIN_SCREENS: Record<string, ComponentType> = {};
