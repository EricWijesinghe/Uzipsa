// Queued job photos on the phone: copied into the app's own documents folder, removed with the job or on sign-out.
import { Directory, File, Paths } from 'expo-file-system';

import type { PhotoFiles } from './photos';

const folder = () => {
  const dir = new Directory(Paths.document, 'team-photos');
  if (!dir.exists) dir.create({ intermediates: true });
  return dir;
};

export const deviceFiles: PhotoFiles = {
  async keep(sourceUri, id) {
    const copy = new File(folder(), `${id}.jpg`);
    await new File(sourceUri).copy(copy);
    return copy.uri;
  },
  async discard(uri) {
    const f = new File(uri);
    if (f.exists) f.delete();
  },
};
