package com.almonium.lexicon.controller.open;

import com.almonium.lexicon.service.LanguageCoverage;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/public/lexicon/languages")
@CrossOrigin
@RequiredArgsConstructor
public class LanguageCoverageController {
    private final LanguageCoverage service;

    @GetMapping
    public ResponseEntity<LanguageCoverage.Coverage> coverage() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.coverage());
    }

    @GetMapping("/indexes")
    public ResponseEntity<List<Map<String, Object>>> indexes() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.indexes());
    }
}
