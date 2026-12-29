import type { CarPlayCoverRefresh, CarPlayCoverSource } from './carplayCovers';

/** Symbol a row shows when it has no cover; each car maps it to its own image. */
export type CarPlayIcon =
  | 'home' | 'library' | 'playlists' | 'lucky' | 'shuffle' | 'resume' | 'heart' | 'download' | 'radio';

/** One row in a CarPlay list: `browse` rows open `node`, the others play it. */
export interface CarPlayItem {
  node: string;
  title: string;
  subtitle?: string;
  browse: boolean;
  /** Absolute path of the row's cover on disk. */
  image?: string;
  cover?: CarPlayCoverSource;
  icon?: CarPlayIcon;
}

export interface CarPlaySection {
  header?: string;
  items: CarPlayItem[];
  /** A row of covers under `header`; tapping the header opens this node, the full list. */
  more?: string;
}

export interface CarPlayList {
  sections: CarPlaySection[];
  emptyText?: string;
  /** The list could not be loaded; `emptyText` says why. */
  failed?: boolean;
  /** Downloads covers that were not on disk yet; not sent to native. */
  refreshCovers?: CarPlayCoverRefresh;
}
