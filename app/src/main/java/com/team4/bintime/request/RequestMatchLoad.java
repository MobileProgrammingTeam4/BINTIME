package com.team4.bintime.request;

/** 완료 탭 전용 상태. 매칭 조회 실패·지연은 보낸/받은 요청의 상태와 분리한다. */
final class RequestMatchLoad {
    boolean loading;
    String error;
    void start() { loading = true; error = null; }
    void success() { loading = false; error = null; }
    void fail(String message) { loading = false; error = message; }
    boolean isLoading(RequestRepository.Tab tab, boolean requestsLoading) {
        return requestsLoading || tab == RequestRepository.Tab.COMPLETED && loading;
    }
    String error(RequestRepository.Tab tab, String requestsError) {
        return requestsError != null ? requestsError : tab == RequestRepository.Tab.COMPLETED ? error : null;
    }
}
