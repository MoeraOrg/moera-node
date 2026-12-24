package org.moera.node.ui;

import java.util.UUID;
import jakarta.inject.Inject;
import jakarta.servlet.http.HttpServletResponse;

import com.github.jknack.handlebars.springmvc.HandlebarsViewResolver;
import org.moera.lib.UniversalLocation;
import org.moera.node.global.PageNotFoundException;
import org.moera.node.global.RequestContext;
import org.moera.node.global.UiController;
import org.moera.node.global.VirtualPage;
import org.moera.node.operations.EmailVerificationOperations;
import org.moera.node.util.Util;
import org.springframework.http.HttpMethod;
import org.springframework.ui.Model;
import org.springframework.util.ObjectUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.util.UriComponentsBuilder;

@UiController
@RequestMapping("/moera")
public class MoeraUiController {

    @Inject
    private RequestContext requestContext;

    @Inject
    private EmailVerificationOperations emailVerificationOperations;

    @Inject
    private TitleBuilder titleBuilder;

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD})
    @VirtualPage
    public String index() {
        return "redirect:/";
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/change-password", produces = "text/html")
    @VirtualPage(immediateHead = true)
    public String changePassword(Model model) {
        return openClient("Change Password", model);
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/complaints", produces = "text/html")
    @VirtualPage(immediateHead = true)
    public String complaints(Model model) {
        return openClient("Complaints", model);
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/complaints/{id}", produces = "text/html")
    @VirtualPage(immediateHead = true)
    public String complaintsGroup(@PathVariable String id, Model model) {
        return openClient("Complaints", model);
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/compose", produces = "text/html")
    @VirtualPage(immediateHead = true)
    public String compose(Model model) {
        return openClient("New Post", model);
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/connect", produces = "text/html")
    @VirtualPage(immediateHead = true)
    public String connect(Model model) {
        return openClient("Sign In", model);
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/explore", produces = "text/html")
    @VirtualPage(immediateHead = true)
    public String explore(Model model) {
        return openClient("Recommendations", model);
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/explore/people", produces = "text/html")
    @VirtualPage(immediateHead = true)
    public String explorePeople(Model model) {
        return openClient("Top 50", model);
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/favorites", produces = "text/html")
    @VirtualPage(immediateHead = true)
    public String favorites(Model model) {
        return openClient("Favorites", model);
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/grant", produces = "text/html")
    @VirtualPage(immediateHead = true)
    public String grant(Model model) {
        return openClient("Grant", model);
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/instants", produces = "text/html")
    @VirtualPage(immediateHead = true)
    public String instants(Model model) {
        return openClient("Notifications", model);
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/mnemonic", produces = "text/html")
    @VirtualPage(immediateHead = true)
    public String mnemonic(Model model) {
        return openClient("Secret words", model);
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/news", produces = "text/html")
    @VirtualPage(immediateHead = true)
    public String news(Model model) {
        return openClient("News", model);
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/people")
    @VirtualPage
    public String people() {
        return "redirect:/people/subscribers";
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/people/{tab}")
    @VirtualPage
    public String peopleTab(@PathVariable String tab, HttpMethod method, HttpServletResponse response, Model model) {
        if ("subscribers".equals(tab) || "subscriptions".equals(tab)) {
            return "redirect:/people/" + tab;
        }

        if (HttpMethod.HEAD.equals(method)) {
            response.setContentType(HandlebarsViewResolver.DEFAULT_CONTENT_TYPE);
            return null;
        }

        return openClient("People", model);
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/post/{id}")
    @VirtualPage
    public String post(
        @PathVariable String id,
        @RequestParam(name = "comment", required = false) String commentId,
        @RequestParam(name = "media", required = false) String mediaId
    ) {
        UUID commentUuid = Util.uuidOrNull(commentId, PageNotFoundException::new);
        UUID mediaUuid = Util.uuidOrNull(mediaId, PageNotFoundException::new);
        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString("redirect:/post/" + id);
        if (commentUuid != null) {
            builder = builder.queryParam("comment", commentUuid);
        }
        if (mediaUuid != null) {
            builder = builder.queryParam("media", mediaUuid);
        }
        return builder.build().toUriString();
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/profile")
    @VirtualPage
    public String profile() {
        return "redirect:/profile";
    }

    @GetMapping("/profile/verify-email")
    public String verifyEmail(
        @RequestParam(required = false) String token,
        HttpMethod method,
        HttpServletResponse response,
        Model model
    ) {
        if (HttpMethod.HEAD.equals(method)) {
            response.setContentType(HandlebarsViewResolver.DEFAULT_CONTENT_TYPE);
            return null;
        }

        if (ObjectUtils.isEmpty(token)) {
            return openClient("Confirm your e-mail address", model);
        }
        if (!requestContext.getOptions().getBool("profile.email.verified")) {
            emailVerificationOperations.verified(token);
        }

        return "redirect:"
            + UniversalLocation.redirectTo(requestContext.nodeName(), null, "/profile/email-verified", null, null);
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/read-later", produces = "text/html")
    @VirtualPage(immediateHead = true)
    public String readLater(Model model) {
        return openClient("Read Later", model);
    }

    @RequestMapping(
        method = {RequestMethod.GET, RequestMethod.HEAD},
        path = "/recommendation-languages",
        produces = "text/html"
    )
    @VirtualPage(immediateHead = true)
    public String recommendationLanguages(Model model) {
        return openClient("Languages of Recommended Posts", model);
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/search", produces = "text/html")
    @VirtualPage(immediateHead = true)
    public String search(Model model) {
        return openClient("Search", model);
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/settings", produces = "text/html")
    @VirtualPage(immediateHead = true)
    public String settings(Model model) {
        return openClient("Settings", model);
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/settings/{tab}", produces = "text/html")
    @VirtualPage(immediateHead = true)
    public String settingsTab(@PathVariable String tab, Model model) {
        return openClient("Settings", model);
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/signup", produces = "text/html")
    @VirtualPage(immediateHead = true)
    public String signUp(Model model) {
        return openClient("Sign Up", model);
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/start-reading", produces = "text/html")
    @VirtualPage(immediateHead = true)
    public String startReading(Model model) {
        return openClient("Start Reading", model);
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD}, path = "/timeline")
    @VirtualPage
    public String timeline(@RequestParam(required = false) Long before) {
        return before == null ? "redirect:/timeline" : "redirect:/timeline?before=%d".formatted(before);
    }

    private String openClient(String title, Model model) {
        model.addAttribute("pageTitle", titleBuilder.build(title));

        return "client";
    }

}
