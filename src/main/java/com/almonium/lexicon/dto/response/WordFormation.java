package com.almonium.lexicon.dto.response;

/** A reviewed decomposition links to the entire guide, without assigning a meaning. */
public record WordFormation(String form, String kind, String base, boolean baseAvailable) {}
