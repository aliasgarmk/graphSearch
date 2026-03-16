package com.graphsearch.filereader;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * Abstraction over file-reading backends.
 *
 * <p>Implementations must:
 * <ul>
 *   <li>Return file references as {@link Path} objects from {@link #getFiles}.</li>
 *   <li>Extract alphabetic words in document order, lowercased, in {@link #readWords}.</li>
 *   <li>Provide a convenience {@link #readAllWords} that combines the two for a full directory scan.</li>
 * </ul>
 */
public interface FileReader {

    /**
     * Returns all file paths under the given location (recursive).
     *
     * @param sourceLocation directory path or source URI
     * @return ordered list of file references
     * @throws IOException if the location cannot be accessed
     */
    List<Path> getFiles(String sourceLocation) throws IOException;

    /**
     * Reads a single file and returns all words in document order, lowercased.
     * Words are alphabetic tokens only — numbers and punctuation are skipped.
     *
     * @param fileRef file reference returned by {@link #getFiles}
     * @return ordered list of lowercased words
     * @throws IOException if the file cannot be read
     */
    List<String> readWords(Path fileRef) throws IOException;

    /**
     * Reads a single file and returns its raw lines in document order.
     * Preserves original casing and punctuation — callers extract words themselves.
     *
     * @param fileRef file reference returned by {@link #getFiles}
     * @return ordered list of raw lines
     * @throws IOException if the file cannot be read
     */
    List<String> readLines(Path fileRef) throws IOException;

    /**
     * Reads all words from every file under {@code sourceLocation} in file order.
     * Convenience method for the first-pass word collection phase.
     *
     * @param sourceLocation directory path or source URI
     * @return all words across all files, in traversal order
     * @throws IOException if any file cannot be accessed or read
     */
    List<String> readAllWords(String sourceLocation) throws IOException;
}
