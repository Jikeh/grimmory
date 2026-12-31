import type {TagColor} from '../../shared/ui/tag/app-tag.variants';
import type {MoonLinkState} from './data/moon-sync.models';

export const MOON_LINK_COLORS: Record<MoonLinkState, TagColor> = {
  LINKED: 'green',
  NOT_LINKED: 'neutral',
  MOON_FILE_MISSING: 'amber',
  WAITING_FOR_DOWNLOAD: 'neutral',
  NO_ACCESS: 'amber',
  FOLDER_UNAVAILABLE: 'amber',
};
