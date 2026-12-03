package com.mahasbr.service;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.mahasbr.entity.Role;
import com.mahasbr.entity.User;

public class UserDetailsImpl implements UserDetails {
	private static final long serialVersionUID = 1L;

	private Long id;

	private String username;

	@JsonIgnore
	private String password;

	@JsonIgnore
	private Boolean isFirstTimeLogin;

	private Set<Role> roles;

	private Long registryId;
	private Long districtId;

	private boolean enabled = true;

	private Collection<? extends GrantedAuthority> authorities;
	 public UserDetailsImpl(
	            Long id,
	            String username,
	            String password,
	            Collection<? extends GrantedAuthority> authorities,
	            Boolean isFirstTimeLogin,
	            Set<Role> roles,
	            Long registryId,
	            Long districtId
	    ) {
	        this.id = id;
	        this.username = username;
	        this.password = password;
	        this.authorities = authorities;
	        this.isFirstTimeLogin = isFirstTimeLogin;
	        this.roles = roles;
	        this.registryId = registryId;
	        this.districtId = districtId;
	    }

	   

	 public static UserDetailsImpl build(User user) {

		    List<GrantedAuthority> authorities = user.getRoles().stream()
		            .map(role -> new SimpleGrantedAuthority(role.getName()))
		            .collect(Collectors.toList());

		    Long registryId = user.getRegistry() != null
		            ? user.getRegistry().getId()
		            : null;

		    Long districtId = user.getDistrict() != null
		            ? user.getDistrict().getDistrictId()
		            : null;

		    UserDetailsImpl details = new UserDetailsImpl(
		            user.getId(),                 // userId
		            user.getUsername(),           // username
		            user.getPassword(),           // password
		            authorities,                  // authorities
		            user.getIsFirstTimeLogin(),   // first time login flag
		            user.getRoles(),              // roles
		            registryId,                   // ✅ registryId
		            districtId                    // ✅ districtId
		    );
		    details.enabled = !Boolean.FALSE.equals(user.getActive());   // NULL (old rows) = active
		    return details;
		}


	@Override
	public Collection<? extends GrantedAuthority> getAuthorities() {
		return authorities;
	}

	public Long getId() {
		return id;
	}

	@Override
	public String getPassword() {
		return password;
	}

	@Override
	public String getUsername() {
		return username;
	}

	@Override
	public boolean isAccountNonExpired() {
		return true;
	}

	@Override
	public boolean isAccountNonLocked() {
		return true;
	}

	@Override
	public boolean isCredentialsNonExpired() {
		return true;
	}

	@Override
	public boolean isEnabled() {
		return enabled;
	}

	public Set<Role> getRoles() {
		return roles;
	}

	@Override
	public boolean equals(Object o) {
		if (this == o)
			return true;
		if (o == null || getClass() != o.getClass())
			return false;
		UserDetailsImpl user = (UserDetailsImpl) o;
		return Objects.equals(id, user.id);
	}

	public Boolean getIsFirstTimeLogin() {
		return isFirstTimeLogin;
	}

	public void setIsFirstTimeLogin(Boolean isFirstTimeLogin) {
		this.isFirstTimeLogin = isFirstTimeLogin;
	}
	
	 public Long getRegistryId() {
	        return registryId;
	    }

	    public Long getDistrictId() {
	        return districtId;
	    }
}
