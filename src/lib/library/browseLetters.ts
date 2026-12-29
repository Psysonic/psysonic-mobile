/**
 * The letters of the artist or album list, for a screen that opens a long list by letter.
 * An album letter's cursor belongs to the same scope as `runLocalAlbumScopeBrowse`.
 */
import { libraryBrowseLetters } from '@/lib/api/library';
import type { LibraryBrowseLetterDto, LibraryLetterList } from '@/generated/bindings';
import { getLibraryBrowseScope } from './libraryBrowseScope';
import { resolveReadyLibraryBrowseScope } from './libraryReady';

/** `null` without a ready index. */
export async function fetchBrowseLetters(
  serverId: string,
  kind: LibraryLetterList,
): Promise<LibraryBrowseLetterDto[] | null> {
  const ready = await resolveReadyLibraryBrowseScope(serverId, getLibraryBrowseScope());
  if (!ready || ready.pairs.length === 0) return null;
  try {
    return await libraryBrowseLetters(ready.anchorServerKey, kind, ready.pairs);
  } catch {
    return null;
  }
}
