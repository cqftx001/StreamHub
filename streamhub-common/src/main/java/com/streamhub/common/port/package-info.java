/**
 * Cross-module read interfaces. Business modules must not depend on each other: the
 * module that owns the data implements the interface, and other modules inject the interface. Only
 * streamhub-api (and the worker) put the implementations on the same classpath.
 */
package com.streamhub.common.port;
