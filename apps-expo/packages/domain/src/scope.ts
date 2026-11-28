/** What each kind of clean covers, per area (서비스 범위, design p22). */
export type ScopeGroup = 'studio' | 'move' | 'bathKitchen' | 'wholeHome' | 'window' | 'disinfection';
export type ScopeArea = 'room' | 'kitchen' | 'bath' | 'entrance';

export const SCOPE_GROUPS: readonly ScopeGroup[] = [
  'studio',
  'move',
  'bathKitchen',
  'wholeHome',
  'window',
  'disinfection',
];

/**
 * shortcut: client constants, as in the Flutter app (owner design p22); move them to the catalogue's content JSON when
 * the owner wants to edit them in the console.
 */
export const SCOPE: Readonly<Record<ScopeGroup, Partial<Record<ScopeArea, readonly string[]>>>> = {
  studio: {
    room: ['dusting', 'vacuum', 'bedding', 'tidy'],
    kitchen: ['dishes', 'stove', 'fridge'],
    bath: ['bathroom', 'tiles'],
    entrance: ['entrance', 'trash'],
  },
  move: {
    room: ['dusting', 'vacuum', 'windows', 'cabinets'],
    kitchen: ['dishes', 'stove', 'hood', 'cabinets'],
    bath: ['bathroom', 'tiles', 'mold'],
    entrance: ['entrance', 'shoes', 'trash'],
  },
  bathKitchen: {
    kitchen: ['dishes', 'stove', 'hood'],
    bath: ['bathroom', 'tiles', 'mold'],
  },
  wholeHome: {
    room: ['dusting', 'vacuum', 'windows', 'cabinets'],
    kitchen: ['dishes', 'stove', 'hood', 'fridge'],
    bath: ['bathroom', 'tiles', 'mold'],
    entrance: ['entrance', 'shoes', 'trash'],
  },
  window: {
    room: ['windows', 'dusting'],
  },
  disinfection: {
    room: ['pest', 'mite'],
    kitchen: ['sanitize'],
    bath: ['sanitize'],
    entrance: ['pest', 'sick_house'],
  },
};

export function scopeGroupFor(code: string): ScopeGroup {
  switch (code) {
    case 'move_in':
    case 'move_out':
      return 'move';
    case 'bathroom':
    case 'kitchen':
      return 'bathKitchen';
    case 'whole_home':
      return 'wholeHome';
    case 'window':
      return 'window';
    case 'disinfection':
      return 'disinfection';
    default:
      return 'studio';
  }
}

export const isScopeGroup = (v: unknown): v is ScopeGroup => SCOPE_GROUPS.includes(v as ScopeGroup);
