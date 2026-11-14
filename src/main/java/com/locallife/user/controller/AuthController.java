package com.locallife.user.controller;

import com.locallife.common.api.R;
import com.locallife.user.service.UserService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final UserService userService;

    public record RegisterReq(
            @NotBlank @Pattern(regexp = "^1[3-9]\\d{9}$", message = "bad phone") String phone,
            @NotBlank @Size(min = 6, max = 32) String password,
            String nickname) {}

    public record LoginReq(@NotBlank String phone, @NotBlank String password) {}

    @PostMapping("/register")
    public R<UserService.LoginResult> register(@RequestBody @Valid RegisterReq req) {
        return R.ok(userService.register(req.phone(), req.password(), req.nickname()));
    }

    @PostMapping("/login")
    public R<UserService.LoginResult> login(@RequestBody @Valid LoginReq req) {
        return R.ok(userService.login(req.phone(), req.password()));
    }
}