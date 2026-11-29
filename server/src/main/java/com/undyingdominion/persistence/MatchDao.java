package com.undyingdominion.persistence;

import com.undyingdominion.match.MatchResult;

import java.util.List;

/** Where match results are kept. Throws {@link SaveStoreException} when the store can't be read or written. */
public interface MatchDao {

    void record(MatchResult result);

    /** The latest {@code limit} results, newest first. */
    List<MatchResult> recent(int limit);
}
