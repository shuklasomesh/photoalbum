package app.album.curation;

import com.fasterxml.jackson.databind.JsonNode;

/** Adapter for photo analysis (embeddings + quality signals). Self-hosted worker today. */
public interface PhotoAnalyzer {
    /** Raw analysis JSON as returned by the worker's /v1/analyze contract. */
    JsonNode analyze(byte[] image) throws Exception;

    float[] embedText(String text) throws Exception;
}
