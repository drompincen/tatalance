package com.tatalance.google;

import java.util.Map;

/** Minimal JSON HTTP seam for Google APIs so services can be unit-tested without the network. */
public interface GoogleHttp {
    Map<String, Object> get(String url, String accessToken);
    Map<String, Object> postJson(String url, String accessToken, Object body);
    Map<String, Object> postForm(String url, Map<String, String> form);
}
