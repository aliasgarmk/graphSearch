package com.graphsearch.filereader;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads all text files from a local directory and extracts words.
 * Words are defined as consecutive alphabetic characters only (no digits or punctuation).
 */
public class LocalFileReader implements FileReader {

    private static final Logger log = LoggerFactory.getLogger(LocalFileReader.class);

    // Matches runs of alphabetic characters — ignores numbers, punctuation, symbols
    private static final Pattern WORD_PATTERN = Pattern.compile("[a-zA-Z]+");

    /**
     * Returns all file paths under the given directory (recursive).
     */
    public List<Path> getFiles(String directoryPath) throws IOException {
        Path dir = Path.of(directoryPath);
        if (!Files.isDirectory(dir)) {
            throw new IllegalArgumentException("Not a directory: " + directoryPath);
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            List<Path> files = walk.filter(Files::isRegularFile).toList();
            log.info("Found {} file(s) in {}", files.size(), directoryPath);
            return files;
        }
    }

    /**
     * Reads a single file and returns all words in order, lowercased.
     * Words are extracted via regex so punctuation and numbers are skipped.
     */
    public List<String> readWords(Path filePath) throws IOException {
        log.debug("Reading words from {}", filePath.getFileName());
        List<String> words = new ArrayList<>();
        for (String line : Files.readAllLines(filePath)) {
            Matcher m = WORD_PATTERN.matcher(line);
            while (m.find()) {
                words.add(m.group().toLowerCase());
            }
        }
        log.debug("Read {} words from {}", words.size(), filePath.getFileName());
        return words;
    }

    /**
     * Reads a single file and returns its raw lines in document order.
     */
    public List<String> readLines(Path filePath) throws IOException {
        return Files.readAllLines(filePath);
    }

    /**
     * Reads all words from all files in the directory, in file order.
     * Used for the first pass (prefix/postfix frequency analysis).
     */
    public List<String> readAllWords(String directoryPath) throws IOException {
        List<String> all = new ArrayList<>();
        for (Path file : getFiles(directoryPath)) {
            all.addAll(readWords(file));
        }
        log.info("Total words collected across all files: {}", all.size());
        return all;
    }
}
