package com.tatalance.google;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

import java.util.Map;

@Component
public class RestGoogleHttp implements GoogleHttp {
    private static final ParameterizedTypeReference<Map<String, Object>> MAP = new ParameterizedTypeReference<>() {};
    private final RestClient rest = RestClient.create();

    @Override
    public Map<String, Object> get(String url, String accessToken) {
        return rest.get().uri(url).header("Authorization", "Bearer " + accessToken).retrieve().body(MAP);
    }

    @Override
    public Map<String, Object> postJson(String url, String accessToken, Object body) {
        return rest.post().uri(url).header("Authorization", "Bearer " + accessToken)
                .contentType(MediaType.APPLICATION_JSON).body(body == null ? Map.of() : body).retrieve().body(MAP);
    }

    @Override
    public Map<String, Object> postForm(String url, Map<String, String> form) {
        LinkedMultiValueMap<String, String> body = new LinkedMultiValueMap<>();
        form.forEach(body::add);
        return rest.post().uri(url).contentType(MediaType.APPLICATION_FORM_URLENCODED).body(body).retrieve().body(MAP);
    }
}
