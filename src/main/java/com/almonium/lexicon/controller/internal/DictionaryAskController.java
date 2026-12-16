package com.almonium.lexicon.controller.internal;

import com.almonium.lexicon.ask.DictionaryAnswers;
import com.almonium.lexicon.config.PublisherSignature;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Where another backend asks this one's dictionary, signed with the publisher or the asker secret. The body names the question and
 * carries its arguments, so the signature covers both. Only a backend that holds the dictionary answers.
 */
@RestController
@RequestMapping("/internal/lexicon/ask")
@RequiredArgsConstructor
public class DictionaryAskController {
    private final DictionaryAnswers answers;
    private final PublisherSignature signature;

    @PostMapping
    public ResponseEntity<byte[]> ask(
            @RequestHeader("X-Almonium-Studio-Timestamp") long timestamp,
            @RequestHeader("X-Almonium-Studio-Signature") String signed,
            @RequestBody byte[] body) {
        signature.verifyAsker(timestamp, signed, body);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(answers.to(body));
    }
}
