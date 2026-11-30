package com.team4.bintime.request;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** 한 문서의 잘못된 상태가 다른 요청·매칭 조회를 중단시키지 않게 격리한다. */
final class RequestMatchSnapshot {
    final Map<String, RequestRepository.MatchStatus> statuses = new HashMap<>();
    final Set<String> invalidIds = new HashSet<>();

    static RequestMatchSnapshot parse(Map<String, ?> values) {
        RequestMatchSnapshot result = new RequestMatchSnapshot();
        values.forEach((id, value) -> {
            if ("ACTIVE".equals(value)) result.statuses.put(id, RequestRepository.MatchStatus.ACTIVE);
            else if ("ENDED".equals(value)) result.statuses.put(id, RequestRepository.MatchStatus.ENDED);
            else result.invalidIds.add(id);
        });
        return result;
    }
}
