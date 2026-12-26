import type { FileVersion } from '../git/fileHistory.ts';
import type { Baseline } from './baseline.ts';

/** How long to search for the code of a `Baseline`. */
export const SEARCH_SECONDS = 10;

/** The year 9987, in seconds since the epoch. */
const MAX_TIME = 253_000_000_000;

/** What became of the search for the code of a `Baseline`. */
export type SearchOutcome =
    | {
          readonly status: 'found';
          /** Lines of the block back then. */
          readonly code: readonly string[];
          /** The version of the file it is from, or `undefined` if there was a copy of the code. */
          readonly version: FileVersion | undefined;
      }
    | {
          readonly status: 'missing';
          /** Why the history could not be searched, as the end of a sentence. */
          readonly obstacle?: string;
          /** How many versions had to be searched if there was not enough time for all of them. */
          readonly unfinished?: number;
          /** How many versions were searched. */
          readonly searched: number;
          /** How many could not be read, for example because they were not downloaded. */
          readonly unreadable: number;
      };

/** Tells the user why there is nothing to compare the block of a file with. */
export function describeMissing(
    { status }: Baseline,
    fileName: string,
    { obstacle, unfinished, searched, unreadable }: Omit<Extract<SearchOutcome, { status: 'missing' }>, 'status'>,
): string {
    const code = `The code that this description was ${status === 'verified' ? 'verified against' : 'written for'}`;
    if (obstacle !== undefined) {
        return `${code} was not found, as ${obstacle}.`;
    }
    const sentences = [
        unfinished === undefined ? `${code} was not found.` : `${code} was not found within ${SEARCH_SECONDS} seconds.`,
        unfinished === undefined
            ? `It is ${status === 'verified' ? `neither in the Git history of ${fileName} nor kept on this computer` : `not in the Git history of ${fileName}`}.`
            : `${searched} of ${unfinished} versions of ${fileName} were searched.`,
        ...(unreadable > 0 ? [`${unreadable} ${unreadable === 1 ? 'version is' : 'versions are'} not available on this computer.`] : []),
    ];
    return sentences.join(' ');
}

/** What the code of a `Baseline` is, together with the version of the file it was found in, if any. */
export function describeOrigin({ status }: Baseline, version: FileVersion | undefined): string {
    const origin = version === undefined ? 'kept on this computer' : [version.commit.slice(0, 7), ...dateOf(version.time)].join(', ');
    return `${status === 'verified' ? 'Verified code' : 'Code when it was described'} (${origin})`;
}

/** Year, month, and day in the time zone of the user, or nothing if the author of a commit has claimed an absurd time. */
function dateOf(time: number): string[] {
    const date = new Date(time * 1000);
    return time > 0 && time < MAX_TIME ? [[date.getFullYear(), date.getMonth() + 1, date.getDate()].map((part) => String(part).padStart(2, '0')).join('-')] : [];
}
