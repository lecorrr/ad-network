/**
 * The program that serves ads. It joins the engine with the outside: HTTP for pages, Kafka for campaigns and events, a
 * loan from campaign-service for every campaign, and the click model in C++.
 *
 * <p>Requests are answered on event loops, which never wait for anything. What may take long has a thread of its own: the
 * {@link dev.tkachuk.adnet.server.CatalogFeed}, the {@link dev.tkachuk.adnet.server.Borrower} and the {@link
 * dev.tkachuk.adnet.server.EventPublisher}.
 */
@NullMarked
package dev.tkachuk.adnet.server;

import org.jspecify.annotations.NullMarked;
