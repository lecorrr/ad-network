package dev.tkachuk.adnet.http;

/** The methods a handler can tell apart. A method that is valid but unknown here is {@link #OTHER}. */
public enum HttpMethod {
    GET,
    HEAD,
    POST,
    PUT,
    DELETE,
    OPTIONS,
    OTHER
}
