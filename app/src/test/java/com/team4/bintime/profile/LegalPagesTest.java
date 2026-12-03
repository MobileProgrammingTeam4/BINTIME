package com.team4.bintime.profile;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** 마이 페이지 약관·방침 링크가 #186 Hosting 공개 페이지 주소와 맞는지. */
public class LegalPagesTest {

    @Test
    public void urls_pointToPublicHostingPages() {
        assertEquals("https://bintime-mobile.web.app/privacy", LegalPages.Page.PRIVACY.url());
        assertEquals("https://bintime-mobile.web.app/terms", LegalPages.Page.TERMS.url());
    }

    @Test
    public void chooserOrder_privacyFirst() {
        assertEquals(LegalPages.Page.PRIVACY, LegalPages.Page.values()[0]);
        assertEquals(LegalPages.Page.TERMS, LegalPages.Page.values()[1]);
    }
}
